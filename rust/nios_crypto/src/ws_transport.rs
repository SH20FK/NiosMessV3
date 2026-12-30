use aes_gcm::{
    aead::{Aead, KeyInit, Payload},
    Aes256Gcm, Nonce,
};
use base64::{engine::general_purpose::STANDARD, Engine as _};
use hkdf::Hkdf;
use rand::{rngs::OsRng, RngCore};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::Sha256;
use x25519_dalek::{PublicKey, StaticSecret};
use zeroize::Zeroize;

use crate::error::CryptoError;

const MAX_WS_FRAME_BYTES: usize = 4 * 1024 * 1024;
const WS_HKDF_INFO: &[u8] = b"niosmess-secure-transport";
const KEY_LEN: usize = 32;
const AES_IV_LEN: usize = 12;
const AES_TAG_LEN: usize = 16;

#[derive(Debug, Clone, uniffi::Record)]
pub struct WsKeypair {
    pub private_key_b64: String,
    pub public_key_b64: String,
}

#[derive(Serialize)]
struct EncryptedWsFrame<'a> {
    encrypted: bool,
    data: EncryptedWsData<'a>,
}

#[derive(Serialize)]
struct EncryptedWsData<'a> {
    ciphertext: &'a str,
    iv: &'a str,
    tag: &'a str,
}

#[derive(Deserialize)]
struct RawEncryptedWsData {
    ciphertext: String,
    iv: String,
    tag: String,
}

fn decode_key_32(input_b64: &str, label: &str) -> Result<[u8; KEY_LEN], CryptoError> {
    let mut bytes = STANDARD
        .decode(input_b64.trim())
        .map_err(|e| CryptoError::InvalidBase64(format!("{label}: {e}")))?;
    if bytes.len() != KEY_LEN {
        let len = bytes.len();
        bytes.zeroize();
        return Err(CryptoError::InvalidKey(format!(
            "{label} must be {KEY_LEN} bytes, got {len}"
        )));
    }
    let mut arr = [0u8; KEY_LEN];
    arr.copy_from_slice(&bytes);
    bytes.zeroize();
    Ok(arr)
}

#[uniffi::export]
pub fn generate_ws_keypair() -> WsKeypair {
    let secret = StaticSecret::random_from_rng(OsRng);
    let public = PublicKey::from(&secret);

    let mut priv_bytes = secret.to_bytes();
    let private_key_b64 = STANDARD.encode(priv_bytes);
    priv_bytes.zeroize();

    let public_key_b64 = STANDARD.encode(public.as_bytes());
    WsKeypair {
        private_key_b64,
        public_key_b64,
    }
}

#[uniffi::export]
pub fn derive_ws_transport_key(
    client_private_b64: String,
    server_public_b64: String,
) -> Result<String, CryptoError> {
    let mut priv_bytes = decode_key_32(&client_private_b64, "client_private_b64")?;
    let pub_bytes = decode_key_32(&server_public_b64, "server_public_b64")?;

    let secret = StaticSecret::from(priv_bytes);
    priv_bytes.zeroize();

    let peer_public = PublicKey::from(pub_bytes);
    let shared = secret.diffie_hellman(&peer_public);

    if !shared.was_contributory() {
        return Err(CryptoError::InvalidKey(
            "X25519 shared secret is all zeros".to_string(),
        ));
    }

    let hk = Hkdf::<Sha256>::new(None, shared.as_bytes());
    let mut okm = [0u8; KEY_LEN];
    hk.expand(WS_HKDF_INFO, &mut okm)
        .map_err(|_| CryptoError::InvalidKey("HKDF expansion failed".to_string()))?;

    let encoded = STANDARD.encode(okm);
    okm.zeroize();
    Ok(encoded)
}

#[uniffi::export]
pub fn encrypt_ws_frame(
    transport_key_b64: String,
    plaintext_json: String,
) -> Result<String, CryptoError> {
    if plaintext_json.len() > MAX_WS_FRAME_BYTES {
        return Err(CryptoError::PayloadTooLarge(format!(
            "WS frame exceeds {MAX_WS_FRAME_BYTES} bytes (got {})",
            plaintext_json.len()
        )));
    }

    let mut key_bytes = decode_key_32(&transport_key_b64, "transport_key_b64")?;
    let cipher = Aes256Gcm::new_from_slice(&key_bytes)
        .map_err(|_| {
            key_bytes.zeroize();
            CryptoError::InvalidKey("Invalid AES-256-GCM key length".to_string())
        })?;
    key_bytes.zeroize();

    let mut iv = [0u8; AES_IV_LEN];
    OsRng.fill_bytes(&mut iv);
    let nonce = Nonce::from_slice(&iv);

    let mut json_b64 = STANDARD.encode(plaintext_json.as_bytes());
    let encrypted = cipher
        .encrypt(
            nonce,
            Payload {
                msg: json_b64.as_bytes(),
                aad: b"",
            },
        )
        .map_err(|_| {
            json_b64.zeroize();
            CryptoError::SerializationFailed("AES-256-GCM encryption failed".to_string())
        })?;
    json_b64.zeroize();

    if encrypted.len() < AES_TAG_LEN {
        return Err(CryptoError::SerializationFailed(
            "Encrypted output shorter than GCM tag".to_string(),
        ));
    }

    let split = encrypted.len() - AES_TAG_LEN;
    let ciphertext_b64 = STANDARD.encode(&encrypted[..split]);
    let tag_b64 = STANDARD.encode(&encrypted[split..]);
    let iv_b64 = STANDARD.encode(iv);

    let frame = EncryptedWsFrame {
        encrypted: true,
        data: EncryptedWsData {
            ciphertext: &ciphertext_b64,
            iv: &iv_b64,
            tag: &tag_b64,
        },
    };

    serde_json::to_string(&frame)
        .map_err(|e| CryptoError::SerializationFailed(format!("JSON encode failed: {e}")))
}

#[uniffi::export]
pub fn decrypt_ws_frame(
    transport_key_b64: String,
    raw_frame: String,
) -> Result<String, CryptoError> {
    let parsed: Value = match serde_json::from_str(&raw_frame) {
        Ok(v) => v,
        Err(_) => return Ok(raw_frame),
    };

    let is_encrypted = parsed
        .get("encrypted")
        .and_then(|v| v.as_bool())
        .unwrap_or(false);
    if !is_encrypted {
        return Ok(raw_frame);
    }

    let data_val = parsed
        .get("data")
        .ok_or_else(|| CryptoError::InvalidInput("Missing 'data' field in encrypted frame".to_string()))?;
    let data: RawEncryptedWsData = serde_json::from_value(data_val.clone())
        .map_err(|e| CryptoError::InvalidInput(format!("Invalid encrypted frame data: {e}")))?;

    let ciphertext = STANDARD
        .decode(data.ciphertext.trim())
        .map_err(|e| CryptoError::InvalidBase64(format!("ciphertext: {e}")))?;
    let iv = STANDARD
        .decode(data.iv.trim())
        .map_err(|e| CryptoError::InvalidBase64(format!("iv: {e}")))?;
    let tag = STANDARD
        .decode(data.tag.trim())
        .map_err(|e| CryptoError::InvalidBase64(format!("tag: {e}")))?;

    if iv.len() != AES_IV_LEN {
        return Err(CryptoError::InvalidInput(format!(
            "IV must be {AES_IV_LEN} bytes, got {}",
            iv.len()
        )));
    }
    if tag.len() != AES_TAG_LEN {
        return Err(CryptoError::InvalidInput(format!(
            "Tag must be {AES_TAG_LEN} bytes, got {}",
            tag.len()
        )));
    }

    let mut key_bytes = decode_key_32(&transport_key_b64, "transport_key_b64")?;
    let cipher = Aes256Gcm::new_from_slice(&key_bytes).map_err(|_| {
        key_bytes.zeroize();
        CryptoError::InvalidKey("Invalid AES-256-GCM key length".to_string())
    })?;
    key_bytes.zeroize();

    let mut combined = Vec::with_capacity(ciphertext.len() + tag.len());
    combined.extend_from_slice(&ciphertext);
    combined.extend_from_slice(&tag);

    let nonce = Nonce::from_slice(&iv);
    let mut json_b64_bytes = cipher
        .decrypt(
            nonce,
            Payload {
                msg: &combined,
                aad: b"",
            },
        )
        .map_err(|_| CryptoError::DecryptionFailed("AES-256-GCM decryption failed".to_string()))?;

    let decoded_result = match std::str::from_utf8(&json_b64_bytes) {
        Ok(json_b64) => STANDARD
            .decode(json_b64.trim())
            .map_err(|e| CryptoError::InvalidBase64(format!("decrypted payload: {e}"))),
        Err(e) => Err(CryptoError::DecryptionFailed(format!(
            "Decrypted base64 is not UTF-8: {e}"
        ))),
    };
    json_b64_bytes.zeroize();
    let mut plaintext_bytes = decoded_result?;

    if plaintext_bytes.len() > MAX_WS_FRAME_BYTES {
        let len = plaintext_bytes.len();
        plaintext_bytes.zeroize();
        return Err(CryptoError::PayloadTooLarge(format!(
            "Decrypted WS frame exceeds {MAX_WS_FRAME_BYTES} bytes (got {len})"
        )));
    }

    let plaintext = String::from_utf8(plaintext_bytes)
        .map_err(|e| CryptoError::DecryptionFailed(format!("Decrypted JSON is not UTF-8: {e}")))?;

    Ok(plaintext)
}
