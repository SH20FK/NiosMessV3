mod e2ee;
mod error;
mod ws_transport;

pub use e2ee::{
    compute_key_fingerprint, create_e2ee_identity, open_ordinary_message, seal_ordinary_message,
    LocalIdentityMaterial, OpenedMessage, PeerPublicIdentity, SealMessageRequest,
};
pub use error::CryptoError;
pub use ws_transport::{
    decrypt_ws_frame, derive_ws_transport_key, encrypt_ws_frame, generate_ws_keypair, WsKeypair,
};

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use rand::{rngs::OsRng, RngCore};
use sha2::{Digest, Sha256};
use uuid::Uuid;

uniffi::setup_scaffolding!();

#[derive(Debug, Clone, uniffi::Record)]
pub struct PkcePair {
    pub verifier: String,
    pub challenge_s256: String,
    pub state: String,
    pub nonce: String,
}

fn s256_challenge(verifier: &str) -> String {
    let digest = Sha256::digest(verifier.as_bytes());
    URL_SAFE_NO_PAD.encode(digest)
}

#[uniffi::export]
pub fn generate_pkce_pair() -> PkcePair {
    let mut random_bytes = [0u8; 32];
    OsRng.fill_bytes(&mut random_bytes);
    let verifier = URL_SAFE_NO_PAD.encode(random_bytes);
    let challenge_s256 = s256_challenge(&verifier);
    let state = Uuid::new_v4().to_string();
    let nonce = Uuid::new_v4().to_string();

    PkcePair {
        verifier,
        challenge_s256,
        state,
        nonce,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use aes_gcm::{
        aead::{Aead, KeyInit, Payload},
        Aes256Gcm, Nonce,
    };
    use base64::engine::general_purpose::STANDARD;
    use ed25519_dalek::{Signature, VerifyingKey};
    use serde_json::Value;
    use std::collections::BTreeSet;

    #[test]
    fn pkce_matches_rfc7636_appendix_b_vector() {
        let verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        let expected_challenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
        assert_eq!(s256_challenge(verifier), expected_challenge);
    }

    #[test]
    fn pkce_pair_format_and_uniqueness() {
        let a = generate_pkce_pair();
        let b = generate_pkce_pair();

        // 32 bytes base64url no pad = 43 chars
        assert_eq!(a.verifier.len(), 43);
        assert_eq!(a.challenge_s256.len(), 43);
        assert!(!a.verifier.contains('='));
        assert!(!a.challenge_s256.contains('='));
        assert_eq!(s256_challenge(&a.verifier), a.challenge_s256);
        assert!(Uuid::parse_str(&a.state).is_ok());
        assert!(Uuid::parse_str(&a.nonce).is_ok());
        assert_ne!(a.verifier, b.verifier);
        assert_ne!(a.state, b.state);
        assert_ne!(a.nonce, b.nonce);
    }

    #[test]
    fn ws_handshake_agreement_and_roundtrip() {
        let client = generate_ws_keypair();
        let server = generate_ws_keypair();

        let client_key =
            derive_ws_transport_key(client.private_key_b64, server.public_key_b64).unwrap();
        let server_key =
            derive_ws_transport_key(server.private_key_b64, client.public_key_b64).unwrap();
        assert_eq!(client_key, server_key);
        assert_eq!(STANDARD.decode(&client_key).unwrap().len(), 32);

        let plaintext = r#"{"action":"ping","payload":{"seq":42,"text":"Привет!"}}"#;
        let encrypted = encrypt_ws_frame(client_key.clone(), plaintext.to_string()).unwrap();

        let env: Value = serde_json::from_str(&encrypted).unwrap();
        assert_eq!(env.get("encrypted").and_then(Value::as_bool), Some(true));
        let data = env.get("data").unwrap();
        assert_eq!(
            STANDARD
                .decode(data.get("iv").and_then(Value::as_str).unwrap())
                .unwrap()
                .len(),
            12
        );
        assert_eq!(
            STANDARD
                .decode(data.get("tag").and_then(Value::as_str).unwrap())
                .unwrap()
                .len(),
            16
        );

        let decrypted = decrypt_ws_frame(server_key, encrypted).unwrap();
        assert_eq!(decrypted, plaintext);
    }

    #[test]
    fn ws_decrypt_passthrough_when_unencrypted() {
        let kp = generate_ws_keypair();
        let server = generate_ws_keypair();
        let key = derive_ws_transport_key(kp.private_key_b64, server.public_key_b64).unwrap();

        let plain = r#"{"action":"hello","encrypted":false}"#;
        assert_eq!(decrypt_ws_frame(key.clone(), plain.to_string()).unwrap(), plain);

        let plain_no_flag = r#"{"action":"handshake_ok","public_key":"abc"}"#;
        assert_eq!(
            decrypt_ws_frame(key, plain_no_flag.to_string()).unwrap(),
            plain_no_flag
        );
    }

    #[test]
    fn ws_rejects_tampering_zero_pubkey_and_oversized_frame() {
        let client = generate_ws_keypair();
        let server = generate_ws_keypair();
        let zero_pub = STANDARD.encode([0u8; 32]);
        assert!(matches!(
            derive_ws_transport_key(client.private_key_b64.clone(), zero_pub),
            Err(CryptoError::InvalidKey(_))
        ));

        let key = derive_ws_transport_key(client.private_key_b64, server.public_key_b64).unwrap();
        let encrypted = encrypt_ws_frame(key.clone(), r#"{"ok":true}"#.to_string()).unwrap();

        let mut env: Value = serde_json::from_str(&encrypted).unwrap();
        let tag_b64 = env["data"]["tag"].as_str().unwrap();
        let mut tag = STANDARD.decode(tag_b64).unwrap();
        tag[0] ^= 0x01;
        env["data"]["tag"] = Value::String(STANDARD.encode(tag));
        let tampered = serde_json::to_string(&env).unwrap();
        assert!(matches!(
            decrypt_ws_frame(key.clone(), tampered),
            Err(CryptoError::DecryptionFailed(_))
        ));

        let huge = "a".repeat(4 * 1024 * 1024 + 1);
        assert!(matches!(
            encrypt_ws_frame(key, huge),
            Err(CryptoError::PayloadTooLarge(_))
        ));
    }

    #[test]
    fn e2ee_identity_signature_and_backup_roundtrip() {
        let user_id = 101i64;
        let id = create_e2ee_identity(user_id).unwrap();

        assert!(Uuid::parse_str(&id.epoch).is_ok());
        assert_eq!(id.epoch, id.epoch.to_lowercase());
        assert_eq!(STANDARD.decode(&id.dh_private_b64).unwrap().len(), 32);
        assert_eq!(STANDARD.decode(&id.dh_public_b64).unwrap().len(), 32);
        assert_eq!(STANDARD.decode(&id.ed_seed_b64).unwrap().len(), 32);
        assert_eq!(STANDARD.decode(&id.ed_public_b64).unwrap().len(), 32);
        assert_eq!(STANDARD.decode(&id.backup_key_b64).unwrap().len(), 32);

        let backup_bytes = STANDARD.decode(&id.backup_b64).unwrap();
        assert!((28..=32_768).contains(&backup_bytes.len()));

        // Verify backup decrypts with backup_key_b64
        let backup_key = STANDARD.decode(&id.backup_key_b64).unwrap();
        let cipher = Aes256Gcm::new_from_slice(&backup_key).unwrap();
        let decrypted = cipher
            .decrypt(
                Nonce::from_slice(&backup_bytes[..12]),
                Payload {
                    msg: &backup_bytes[12..],
                    aad: b"",
                },
            )
            .unwrap();
        let backup_json: Value = serde_json::from_slice(&decrypted).unwrap();
        assert_eq!(backup_json["epoch"].as_str(), Some(id.epoch.as_str()));
        assert_eq!(
            backup_json["dh_private_b64"].as_str(),
            Some(id.dh_private_b64.as_str())
        );
        assert_eq!(
            backup_json["ed_seed_b64"].as_str(),
            Some(id.ed_seed_b64.as_str())
        );

        // Verify Ed25519 registration signature
        let expected_msg = format!(
            "niosmess-register-v1:{user_id}:{}:{}:{}:{}",
            id.epoch, id.dh_public_b64, id.ed_public_b64, id.backup_b64
        );
        let ed_pub_bytes: [u8; 32] = STANDARD
            .decode(&id.ed_public_b64)
            .unwrap()
            .try_into()
            .unwrap();
        let sig_bytes: [u8; 64] = STANDARD
            .decode(&id.register_signature_b64)
            .unwrap()
            .try_into()
            .unwrap();
        let vk = VerifyingKey::from_bytes(&ed_pub_bytes).unwrap();
        let sig = Signature::from_bytes(&sig_bytes);
        vk.verify_strict(expected_msg.as_bytes(), &sig).unwrap();
    }

    #[test]
    fn e2ee_seal_and_open_direct_message_with_wire_checks() {
        let alice = create_e2ee_identity(101).unwrap();
        let bob = create_e2ee_identity(102).unwrap();

        let sealed = seal_ordinary_message(SealMessageRequest {
            chat_id: 55,
            sender_id: 101,
            sender_epoch: alice.epoch.clone(),
            sender_dh_public_b64: alice.dh_public_b64.clone(),
            sender_ed_seed_b64: alice.ed_seed_b64.clone(),
            peer: Some(PeerPublicIdentity {
                user_id: 102,
                epoch: bob.epoch.clone(),
                dh_public_b64: bob.dh_public_b64.clone(),
            }),
            reply_to_id: Some(7),
            edit_id: Some(9),
            plaintext: "Секретное сообщение 🔐".to_string(),
        })
        .unwrap();

        // Inspect wire envelope structure
        let env: Value = serde_json::from_slice(&STANDARD.decode(&sealed).unwrap()).unwrap();
        let body_str = env["body"].as_str().unwrap();
        let body: Value = serde_json::from_str(body_str).unwrap();

        let keys: BTreeSet<&str> = body
            .as_object()
            .unwrap()
            .keys()
            .map(String::as_str)
            .collect();
        let expected_keys: BTreeSet<&str> = [
            "v", "chat", "sender", "epoch", "id", "reply", "edit", "ephemeral", "boxes", "cipher",
        ]
        .into_iter()
        .collect();
        assert_eq!(keys, expected_keys);
        assert_eq!(body["v"].as_u64(), Some(1));
        assert_eq!(body["chat"].as_i64(), Some(55));
        assert_eq!(body["sender"].as_i64(), Some(101));
        assert_eq!(body["reply"].as_i64(), Some(7));
        assert_eq!(body["edit"].as_i64(), Some(9));

        let boxes = body["boxes"].as_object().unwrap();
        assert_eq!(boxes.len(), 2);
        for uid in ["101", "102"] {
            let box_bytes = STANDARD
                .decode(boxes[uid]["box"].as_str().unwrap())
                .unwrap();
            assert_eq!(box_bytes.len(), 60);
        }
        let cipher_bytes = STANDARD.decode(body["cipher"].as_str().unwrap()).unwrap();
        assert!(cipher_bytes.len() >= 28);

        // Both Bob and Alice can open
        let opened_by_bob = open_ordinary_message(
            sealed.clone(),
            102,
            bob.dh_private_b64.clone(),
            Some(alice.ed_public_b64.clone()),
        )
        .unwrap();
        assert_eq!(opened_by_bob.chat_id, 55);
        assert_eq!(opened_by_bob.sender_id, 101);
        assert_eq!(opened_by_bob.sender_epoch, alice.epoch);
        assert_eq!(opened_by_bob.reply_to_id, Some(7));
        assert_eq!(opened_by_bob.edit_id, Some(9));
        assert_eq!(opened_by_bob.plaintext, "Секретное сообщение 🔐");

        let opened_by_alice = open_ordinary_message(
            sealed.clone(),
            101,
            alice.dh_private_b64.clone(),
            Some(alice.ed_public_b64.clone()),
        )
        .unwrap();
        assert_eq!(opened_by_alice.plaintext, "Секретное сообщение 🔐");
        assert_eq!(opened_by_alice.operation_id, opened_by_bob.operation_id);

        // Wrong expected sender key fails verification
        assert!(matches!(
            open_ordinary_message(
                sealed.clone(),
                102,
                bob.dh_private_b64.clone(),
                Some(bob.ed_public_b64.clone()),
            ),
            Err(CryptoError::VerificationFailed(_))
        ));

        // Tampered cipher fails decryption (even without signature check)
        let mut tampered_env = env.clone();
        let mut tampered_body = body.clone();
        let mut ct = cipher_bytes.clone();
        let last_idx = ct.len() - 1;
        ct[last_idx] ^= 0xFF;
        tampered_body["cipher"] = Value::String(STANDARD.encode(ct));
        tampered_env["body"] = Value::String(serde_json::to_string(&tampered_body).unwrap());
        let tampered_b64 = STANDARD.encode(serde_json::to_vec(&tampered_env).unwrap());
        assert!(matches!(
            open_ordinary_message(tampered_b64.clone(), 102, bob.dh_private_b64.clone(), None),
            Err(CryptoError::DecryptionFailed(_))
        ));
        assert!(matches!(
            open_ordinary_message(
                tampered_b64,
                102,
                bob.dh_private_b64.clone(),
                Some(alice.ed_public_b64.clone()),
            ),
            Err(CryptoError::VerificationFailed(_))
        ));

        // Tampered AAD (modified operation id) fails decryption
        let mut tampered_id_env = env.clone();
        let mut tampered_id_body = body.clone();
        tampered_id_body["id"] = Value::String(Uuid::new_v4().to_string());
        tampered_id_env["body"] = Value::String(serde_json::to_string(&tampered_id_body).unwrap());
        let tampered_id_b64 = STANDARD.encode(serde_json::to_vec(&tampered_id_env).unwrap());
        assert!(matches!(
            open_ordinary_message(tampered_id_b64, 102, bob.dh_private_b64, None),
            Err(CryptoError::DecryptionFailed(_))
        ));
    }

    #[test]
    fn e2ee_saved_messages_has_single_self_box() {
        let alice = create_e2ee_identity(101).unwrap();

        for peer in [
            None,
            Some(PeerPublicIdentity {
                user_id: 101,
                epoch: alice.epoch.clone(),
                dh_public_b64: alice.dh_public_b64.clone(),
            }),
        ] {
            let sealed = seal_ordinary_message(SealMessageRequest {
                chat_id: 1,
                sender_id: 101,
                sender_epoch: alice.epoch.clone(),
                sender_dh_public_b64: alice.dh_public_b64.clone(),
                sender_ed_seed_b64: alice.ed_seed_b64.clone(),
                peer,
                reply_to_id: None,
                edit_id: None,
                plaintext: "note to self".to_string(),
            })
            .unwrap();

            let env: Value = serde_json::from_slice(&STANDARD.decode(&sealed).unwrap()).unwrap();
            let body: Value = serde_json::from_str(env["body"].as_str().unwrap()).unwrap();
            let boxes = body["boxes"].as_object().unwrap();
            assert_eq!(boxes.len(), 1);
            assert!(boxes.contains_key("101"));

            let opened = open_ordinary_message(
                sealed,
                101,
                alice.dh_private_b64.clone(),
                Some(alice.ed_public_b64.clone()),
            )
            .unwrap();
            assert_eq!(opened.plaintext, "note to self");
            assert_eq!(opened.reply_to_id, None);
            assert_eq!(opened.edit_id, None);
        }
    }

    #[test]
    fn key_fingerprint_format_and_sensitivity() {
        let a = create_e2ee_identity(1).unwrap();
        let b = create_e2ee_identity(2).unwrap();

        let fp_a1 = compute_key_fingerprint(a.dh_public_b64.clone(), a.ed_public_b64.clone());
        let fp_a2 = compute_key_fingerprint(a.dh_public_b64.clone(), a.ed_public_b64.clone());
        let fp_b = compute_key_fingerprint(b.dh_public_b64, b.ed_public_b64);

        assert_eq!(fp_a1, fp_a2);
        assert_ne!(fp_a1, fp_b);
        let groups: Vec<&str> = fp_a1.split(' ').collect();
        assert_eq!(groups.len(), 8);
        for g in groups {
            assert_eq!(g.len(), 4);
            assert!(g.chars().all(|c| c.is_ascii_digit() || ('A'..='F').contains(&c)));
        }
    }
}
