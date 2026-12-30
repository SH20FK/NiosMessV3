#[derive(Debug, thiserror::Error, uniffi::Error)]
#[uniffi(flat_error)]
pub enum CryptoError {
    #[error("Invalid input: {0}")]
    InvalidInput(String),

    #[error("Invalid key: {0}")]
    InvalidKey(String),

    #[error("Invalid base64: {0}")]
    InvalidBase64(String),

    #[error("Decryption failed: {0}")]
    DecryptionFailed(String),

    #[error("Verification failed: {0}")]
    VerificationFailed(String),

    #[error("Serialization failed: {0}")]
    SerializationFailed(String),

    #[error("Payload too large: {0}")]
    PayloadTooLarge(String),
}
