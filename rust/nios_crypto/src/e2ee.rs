use std::collections::BTreeMap;

use aes_gcm::{
    aead::{Aead, KeyInit, Payload},
    Aes256Gcm, Nonce,
};
use base64::{engine::general_purpose::STANDARD, Engine as _};
use ed25519_dalek::{Signature, Signer, SigningKey, VerifyingKey};
use hkdf::Hkdf;
use rand::{rngs::OsRng, RngCore};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use uuid::Uuid;
use x25519_dalek::{PublicKey, StaticSecret};
use zeroize::Zeroize;

use crate::error::CryptoError;

const KEY_LEN: usize = 32;
const AES_NONCE_LEN: usize = 12;
const AES_TAG_LEN: usize = 16;
const ED_SIG_LEN: usize = 64;
const BACKUP_MIN_BYTES: usize = 28;
const BACKUP_MAX_BYTES: usize = 32_768;
const BOX_LEN_BYTES: usize = 60; // 12 (nonce) + 32 (CEK) + 16 (tag)
const CIPHER_MIN_BYTES: usize = 28; // 12 (nonce) + 0 (ct) + 16 (tag)

#[derive(Debug, Clone, uniffi::Record)]
pub struct LocalIdentityMaterial {
    pub epoch: String,
    pub dh_private_b64: String,
    pub dh_public_b64: String,
    pub ed_seed_b64: String,
    pub ed_public_b64: String,
    pub backup_key_b64: String,
    pub backup_b64: String,
    pub register_signature_b64: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PeerPublicIdentity {
    pub user_id: i64,
    pub epoch: String,
    pub dh_public_b64: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SealMessageRequest {
    pub chat_id: i64,
    pub sender_id: i64,
    pub sender_epoch: String,
    pub sender_dh_public_b64: String,
    pub sender_ed_seed_b64: String,
    pub peer: Option<PeerPublicIdentity>,
    pub reply_to_id: Option<i64>,
    pub edit_id: Option<i64>,
    pub plaintext: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct OpenedMessage {
    pub chat_id: i64,
    pub sender_id: i64,
    pub sender_epoch: String,
    pub operation_id: String,
    pub reply_to_id: Option<i64>,
    pub edit_id: Option<i64>,
    pub plaintext: String,
}

#[derive(Serialize)]
struct BackupPayload<'a> {
    epoch: &'a str,
    dh_private_b64: &'a str,
    ed_seed_b64: &'a str,
}

#[derive(Serialize)]
struct CipherPayload<'a> {
    v: u32,
    text: &'a str,
}

#[derive(Deserialize)]
struct CipherPayloadOwned {
    v: u32,
    text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct BoxEntry {
    epoch: String,
    #[serde(rename = "box")]
    key_box: String,
}

#[derive(Serialize)]
struct MessageBodyRef<'a> {
    v: u32,
    chat: i64,
    sender: i64,
    epoch: &'a str,
    id: &'a str,
    reply: Option<i64>,
    edit: Option<i64>,
    ephemeral: &'a str,
    boxes: &'a BTreeMap<String, BoxEntry>,
    cipher: &'a str,
}

#[derive(Deserialize)]
struct MessageBodyOwned {
    v: u32,
    chat: i64,
    sender: i64,
    epoch: String,
    id: String,
    reply: Option<i64>,
    edit: Option<i64>,
    ephemeral: String,
    boxes: BTreeMap<String, BoxEntry>,
    cipher: String,
}

#[derive(Serialize, Deserialize)]
struct OuterEnvelope {
    body: String,
    signature: String,
}

fn decode_fixed<const N: usize>(input_b64: &str, label: &str) -> Result<[u8; N], CryptoError> {
    let mut bytes = STANDARD
        .decode(input_b64.trim())
        .map_err(|e| CryptoError::InvalidBase64(format!("{label}: {e}")))?;
    if bytes.len() != N {
        let len = bytes.len();
        bytes.zeroize();
        return Err(CryptoError::InvalidKey(format!(
            "{label} must be {N} bytes, got {len}"
        )));
    }
    let mut out = [0u8; N];
    out.copy_from_slice(&bytes);
    bytes.zeroize();
    Ok(out)
}

fn aes_gcm_encrypt_packed(key: &[u8; KEY_LEN], plaintext: &[u8], aad: &[u8]) -> Result<Vec<u8>, CryptoError> {
    let cipher = Aes256Gcm::new_from_slice(key)
        .map_err(|_| CryptoError::InvalidKey("Invalid AES-256-GCM key length".to_string()))?;
    let mut nonce_bytes = [0u8; AES_NONCE_LEN];
    OsRng.fill_bytes(&mut nonce_bytes);
    let nonce = Nonce::from_slice(&nonce_bytes);
    let ct_and_tag = cipher
        .encrypt(
            nonce,
            Payload {
                msg: plaintext,
                aad,
            },
        )
        .map_err(|_| CryptoError::SerializationFailed("AES-256-GCM encryption failed".to_string()))?;

    let mut out = Vec::with_capacity(AES_NONCE_LEN + ct_and_tag.len());
    out.extend_from_slice(&nonce_bytes);
    out.extend_from_slice(&ct_and_tag);
    Ok(out)
}

fn aes_gcm_decrypt_packed(key: &[u8; KEY_LEN], packed: &[u8], aad: &[u8]) -> Result<Vec<u8>, CryptoError> {
    if packed.len() < AES_NONCE_LEN + AES_TAG_LEN {
        return Err(CryptoError::DecryptionFailed(
            "Ciphertext shorter than nonce + tag".to_string(),
        ));
    }
    let cipher = Aes256Gcm::new_from_slice(key)
        .map_err(|_| CryptoError::InvalidKey("Invalid AES-256-GCM key length".to_string()))?;
    let nonce = Nonce::from_slice(&packed[..AES_NONCE_LEN]);
    cipher
        .decrypt(
            nonce,
            Payload {
                msg: &packed[AES_NONCE_LEN..],
                aad,
            },
        )
        .map_err(|_| CryptoError::DecryptionFailed("AES-256-GCM decryption failed".to_string()))
}

fn derive_box_wrap_key(
    shared_secret: &[u8; KEY_LEN],
    eph_pub_bytes: &[u8; KEY_LEN],
    chat_id: i64,
    user_id: i64,
    epoch: &str,
) -> Result<[u8; KEY_LEN], CryptoError> {
    let info = format!("niosmess-v3-box:{chat_id}:{user_id}:{epoch}");
    let hk = Hkdf::<Sha256>::new(Some(eph_pub_bytes), shared_secret);
    let mut wrap_key = [0u8; KEY_LEN];
    hk.expand(info.as_bytes(), &mut wrap_key)
        .map_err(|_| CryptoError::InvalidKey("HKDF expansion failed for key box".to_string()))?;
    Ok(wrap_key)
}

#[uniffi::export]
pub fn create_e2ee_identity(user_id: i64) -> Result<LocalIdentityMaterial, CryptoError> {
    if user_id <= 0 {
        return Err(CryptoError::InvalidInput(format!(
            "user_id must be positive, got {user_id}"
        )));
    }

    let epoch = Uuid::new_v4().to_string();

    let dh_secret = StaticSecret::random_from_rng(OsRng);
    let dh_public = PublicKey::from(&dh_secret);
    let mut dh_priv_bytes = dh_secret.to_bytes();
    let dh_private_b64 = STANDARD.encode(dh_priv_bytes);
    dh_priv_bytes.zeroize();
    let dh_public_b64 = STANDARD.encode(dh_public.as_bytes());

    let ed_signing = SigningKey::generate(&mut OsRng);
    let ed_verifying = ed_signing.verifying_key();
    let mut ed_seed_bytes = ed_signing.to_bytes();
    let ed_seed_b64 = STANDARD.encode(ed_seed_bytes);
    ed_seed_bytes.zeroize();
    let ed_public_b64 = STANDARD.encode(ed_verifying.to_bytes());

    let mut backup_key = [0u8; KEY_LEN];
    OsRng.fill_bytes(&mut backup_key);
    let backup_key_b64 = STANDARD.encode(backup_key);

    let mut backup_json = serde_json::to_vec(&BackupPayload {
        epoch: &epoch,
        dh_private_b64: &dh_private_b64,
        ed_seed_b64: &ed_seed_b64,
    })
    .map_err(|e| {
        backup_key.zeroize();
        CryptoError::SerializationFailed(format!("Backup JSON encode failed: {e}"))
    })?;

    let backup_bytes = aes_gcm_encrypt_packed(&backup_key, &backup_json, b"");
    backup_key.zeroize();
    backup_json.zeroize();
    let backup_bytes = backup_bytes?;

    if !(BACKUP_MIN_BYTES..=BACKUP_MAX_BYTES).contains(&backup_bytes.len()) {
        return Err(CryptoError::PayloadTooLarge(format!(
            "Backup size {} outside valid range {}..={}",
            backup_bytes.len(),
            BACKUP_MIN_BYTES,
            BACKUP_MAX_BYTES
        )));
    }
    let backup_b64 = STANDARD.encode(&backup_bytes);

    let register_msg = format!(
        "niosmess-register-v1:{user_id}:{epoch}:{dh_public_b64}:{ed_public_b64}:{backup_b64}"
    );
    let signature = ed_signing.sign(register_msg.as_bytes());
    let register_signature_b64 = STANDARD.encode(signature.to_bytes());

    Ok(LocalIdentityMaterial {
        epoch,
        dh_private_b64,
        dh_public_b64,
        ed_seed_b64,
        ed_public_b64,
        backup_key_b64,
        backup_b64,
        register_signature_b64,
    })
}

#[uniffi::export]
pub fn seal_ordinary_message(req: SealMessageRequest) -> Result<String, CryptoError> {
    if req.sender_epoch.trim().is_empty() {
        return Err(CryptoError::InvalidInput("sender_epoch must not be empty".to_string()));
    }
    if let Some(ref peer) = req.peer {
        if peer.epoch.trim().is_empty() {
            return Err(CryptoError::InvalidInput("peer.epoch must not be empty".to_string()));
        }
    }

    let sender_dh_pub_bytes = decode_fixed::<KEY_LEN>(&req.sender_dh_public_b64, "sender_dh_public_b64")?;
    let mut ed_seed_bytes = decode_fixed::<KEY_LEN>(&req.sender_ed_seed_b64, "sender_ed_seed_b64")?;
    let ed_signing = SigningKey::from_bytes(&ed_seed_bytes);
    ed_seed_bytes.zeroize();

    let peer_dh_pub_bytes = match req.peer {
        Some(ref peer) if peer.user_id != req.sender_id => {
            Some(decode_fixed::<KEY_LEN>(&peer.dh_public_b64, "peer.dh_public_b64")?)
        }
        _ => None,
    };

    let operation_id = Uuid::new_v4().to_string();

    let mut cek = [0u8; KEY_LEN];
    OsRng.fill_bytes(&mut cek);

    let eph_secret = StaticSecret::random_from_rng(OsRng);
    let eph_public = PublicKey::from(&eph_secret);
    let eph_pub_bytes = eph_public.to_bytes();
    let ephemeral_b64 = STANDARD.encode(eph_pub_bytes);

    let mut cipher_payload = serde_json::to_vec(&CipherPayload {
        v: 3,
        text: &req.plaintext,
    })
    .map_err(|e| {
        cek.zeroize();
        CryptoError::SerializationFailed(format!("Cipher payload encode failed: {e}"))
    })?;

    let aad = format!("niosmess-v3-cipher:{}:{}:{}", req.chat_id, req.sender_id, operation_id);
    let cipher_bytes = aes_gcm_encrypt_packed(&cek, &cipher_payload, aad.as_bytes());
    cipher_payload.zeroize();
    let cipher_bytes = match cipher_bytes {
        Ok(b) => b,
        Err(e) => {
            cek.zeroize();
            return Err(e);
        }
    };
    if cipher_bytes.len() < CIPHER_MIN_BYTES {
        cek.zeroize();
        return Err(CryptoError::SerializationFailed(
            "Cipher output shorter than minimum 28 bytes".to_string(),
        ));
    }
    let cipher_b64 = STANDARD.encode(&cipher_bytes);

    let mut recipients: Vec<(i64, &str, [u8; KEY_LEN])> = Vec::with_capacity(2);
    recipients.push((req.sender_id, &req.sender_epoch, sender_dh_pub_bytes));
    if let (Some(ref peer), Some(peer_pub)) = (&req.peer, peer_dh_pub_bytes) {
        recipients.push((peer.user_id, &peer.epoch, peer_pub));
    }

    let mut boxes = BTreeMap::new();
    for (uid, epoch, recipient_pub_bytes) in recipients {
        let recipient_pub = PublicKey::from(recipient_pub_bytes);
        let shared = eph_secret.diffie_hellman(&recipient_pub);
        if !shared.was_contributory() {
            cek.zeroize();
            return Err(CryptoError::InvalidKey(format!(
                "Low-order DH public key for user {uid}"
            )));
        }

        let mut wrap_key = match derive_box_wrap_key(
            shared.as_bytes(),
            &eph_pub_bytes,
            req.chat_id,
            uid,
            epoch,
        ) {
            Ok(k) => k,
            Err(e) => {
                cek.zeroize();
                return Err(e);
            }
        };

        let box_bytes = aes_gcm_encrypt_packed(&wrap_key, &cek, b"");
        wrap_key.zeroize();
        let box_bytes = match box_bytes {
            Ok(b) => b,
            Err(e) => {
                cek.zeroize();
                return Err(e);
            }
        };

        if box_bytes.len() != BOX_LEN_BYTES {
            cek.zeroize();
            return Err(CryptoError::SerializationFailed(format!(
                "Expected wrapped box of {BOX_LEN_BYTES} bytes, got {}",
                box_bytes.len()
            )));
        }

        boxes.insert(
            uid.to_string(),
            BoxEntry {
                epoch: epoch.to_string(),
                key_box: STANDARD.encode(&box_bytes),
            },
        );
    }
    cek.zeroize();

    let body = serde_json::to_string(&MessageBodyRef {
        v: 1,
        chat: req.chat_id,
        sender: req.sender_id,
        epoch: &req.sender_epoch,
        id: &operation_id,
        reply: req.reply_to_id,
        edit: req.edit_id,
        ephemeral: &ephemeral_b64,
        boxes: &boxes,
        cipher: &cipher_b64,
    })
    .map_err(|e| CryptoError::SerializationFailed(format!("Body JSON encode failed: {e}")))?;

    let sig = ed_signing.sign(body.as_bytes());
    let signature_b64 = STANDARD.encode(sig.to_bytes());

    let envelope_json = serde_json::to_vec(&OuterEnvelope {
        body,
        signature: signature_b64,
    })
    .map_err(|e| CryptoError::SerializationFailed(format!("Envelope JSON encode failed: {e}")))?;

    Ok(STANDARD.encode(envelope_json))
}

#[uniffi::export]
pub fn open_ordinary_message(
    e2ee_content_b64: String,
    own_user_id: i64,
    own_dh_private_b64: String,
    expected_sender_ed_b64: Option<String>,
) -> Result<OpenedMessage, CryptoError> {
    let envelope_bytes = STANDARD
        .decode(e2ee_content_b64.trim())
        .map_err(|e| CryptoError::InvalidBase64(format!("e2ee_content_b64: {e}")))?;
    let envelope: OuterEnvelope = serde_json::from_slice(&envelope_bytes)
        .map_err(|e| CryptoError::InvalidInput(format!("Invalid E2EE envelope JSON: {e}")))?;

    let sig_bytes = decode_fixed::<ED_SIG_LEN>(&envelope.signature, "signature")?;
    let signature = Signature::from_bytes(&sig_bytes);

    if let Some(ref sender_ed_b64) = expected_sender_ed_b64 {
        let ed_pub_bytes = decode_fixed::<KEY_LEN>(sender_ed_b64, "expected_sender_ed_b64")?;
        let verifying_key = VerifyingKey::from_bytes(&ed_pub_bytes)
            .map_err(|e| CryptoError::InvalidKey(format!("Invalid Ed25519 public key: {e}")))?;
        verifying_key
            .verify_strict(envelope.body.as_bytes(), &signature)
            .map_err(|_| CryptoError::VerificationFailed("Ed25519 signature verification failed".to_string()))?;
    }

    let body: MessageBodyOwned = serde_json::from_str(&envelope.body)
        .map_err(|e| CryptoError::InvalidInput(format!("Invalid E2EE body JSON: {e}")))?;
    if body.v != 1 {
        return Err(CryptoError::InvalidInput(format!(
            "Unsupported E2EE body version: {}",
            body.v
        )));
    }

    let eph_pub_bytes = decode_fixed::<KEY_LEN>(&body.ephemeral, "ephemeral")?;
    let cipher_bytes = STANDARD
        .decode(body.cipher.trim())
        .map_err(|e| CryptoError::InvalidBase64(format!("cipher: {e}")))?;
    if cipher_bytes.len() < CIPHER_MIN_BYTES {
        return Err(CryptoError::DecryptionFailed(format!(
            "Cipher shorter than minimum {CIPHER_MIN_BYTES} bytes"
        )));
    }

    let own_box = body
        .boxes
        .get(&own_user_id.to_string())
        .ok_or_else(|| CryptoError::DecryptionFailed(format!("Missing key box for user {own_user_id}")))?;
    let box_bytes = STANDARD
        .decode(own_box.key_box.trim())
        .map_err(|e| CryptoError::InvalidBase64(format!("box: {e}")))?;
    if box_bytes.len() != BOX_LEN_BYTES {
        return Err(CryptoError::DecryptionFailed(format!(
            "Key box must be {BOX_LEN_BYTES} bytes, got {}",
            box_bytes.len()
        )));
    }

    let mut own_dh_priv_bytes = decode_fixed::<KEY_LEN>(&own_dh_private_b64, "own_dh_private_b64")?;
    let own_dh_secret = StaticSecret::from(own_dh_priv_bytes);
    own_dh_priv_bytes.zeroize();

    let eph_pub = PublicKey::from(eph_pub_bytes);
    let shared = own_dh_secret.diffie_hellman(&eph_pub);
    if !shared.was_contributory() {
        return Err(CryptoError::InvalidKey(
            "Low-order ephemeral DH public key".to_string(),
        ));
    }

    let mut wrap_key = derive_box_wrap_key(
        shared.as_bytes(),
        &eph_pub_bytes,
        body.chat,
        own_user_id,
        &own_box.epoch,
    )?;

    let cek_vec = aes_gcm_decrypt_packed(&wrap_key, &box_bytes, b"");
    wrap_key.zeroize();
    let mut cek_vec = cek_vec?;
    if cek_vec.len() != KEY_LEN {
        cek_vec.zeroize();
        return Err(CryptoError::DecryptionFailed(
            "Unwrapped CEK must be 32 bytes".to_string(),
        ));
    }
    let mut cek = [0u8; KEY_LEN];
    cek.copy_from_slice(&cek_vec);
    cek_vec.zeroize();

    let aad = format!("niosmess-v3-cipher:{}:{}:{}", body.chat, body.sender, body.id);
    let plaintext_json = aes_gcm_decrypt_packed(&cek, &cipher_bytes, aad.as_bytes());
    cek.zeroize();
    let mut plaintext_json = plaintext_json?;

    let payload: CipherPayloadOwned = serde_json::from_slice(&plaintext_json).map_err(|e| {
        plaintext_json.zeroize();
        CryptoError::DecryptionFailed(format!("Invalid decrypted payload JSON: {e}"))
    })?;
    plaintext_json.zeroize();

    if payload.v != 3 {
        return Err(CryptoError::DecryptionFailed(format!(
            "Unsupported inner payload version: {}",
            payload.v
        )));
    }

    Ok(OpenedMessage {
        chat_id: body.chat,
        sender_id: body.sender,
        sender_epoch: body.epoch,
        operation_id: body.id,
        reply_to_id: body.reply,
        edit_id: body.edit,
        plaintext: payload.text,
    })
}

#[uniffi::export]
pub fn compute_key_fingerprint(dh_public_b64: String, ed_public_b64: String) -> String {
    let dh_bytes = STANDARD
        .decode(dh_public_b64.trim())
        .unwrap_or_else(|_| dh_public_b64.as_bytes().to_vec());
    let ed_bytes = STANDARD
        .decode(ed_public_b64.trim())
        .unwrap_or_else(|_| ed_public_b64.as_bytes().to_vec());

    let mut hasher = Sha256::new();
    hasher.update(&dh_bytes);
    hasher.update([0x00u8]);
    hasher.update(&ed_bytes);
    let digest = hasher.finalize();

    let hex: String = digest[..16].iter().map(|b| format!("{b:02X}")).collect();
    hex.as_bytes()
        .chunks(4)
        .map(|chunk| std::str::from_utf8(chunk).unwrap_or(""))
        .collect::<Vec<_>>()
        .join(" ")
}
