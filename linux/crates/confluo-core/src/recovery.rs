use thiserror::Error;

/// Base58 alphabet used by Matrix SSSS Recovery Keys (Bitcoin Base58, excluding 0, O, I, l).
const BASE58_ALPHABET: &str = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

#[derive(Debug, Clone, PartialEq, Eq, Error)]
pub enum RecoveryKeyError {
    #[error("La Recovery Key è vuota")]
    Empty,
    #[error("La Recovery Key deve iniziare con 'Es'")]
    InvalidPrefix,
    #[error("Lunghezza non valida ({len} caratteri; attesi 48–60 caratteri Base58)")]
    InvalidLength { len: usize },
    #[error("Carattere Base58 non valido: '{ch}'")]
    InvalidCharacter { ch: char },
}

/// Strip whitespace/hyphens and validate a Matrix SSSS Recovery Key (`Es...`, 48-60 Base58 chars).
pub fn validate_recovery_key(input: &str) -> Result<String, RecoveryKeyError> {
    let cleaned: String = input
        .chars()
        .filter(|c| !c.is_whitespace() && *c != '-')
        .collect();

    if cleaned.is_empty() {
        return Err(RecoveryKeyError::Empty);
    }
    if !cleaned.starts_with("Es") {
        return Err(RecoveryKeyError::InvalidPrefix);
    }
    if !(48..=60).contains(&cleaned.len()) {
        return Err(RecoveryKeyError::InvalidLength { len: cleaned.len() });
    }
    for ch in cleaned.chars() {
        if !BASE58_ALPHABET.contains(ch) {
            return Err(RecoveryKeyError::InvalidCharacter { ch });
        }
    }
    Ok(cleaned)
}

/// Format a Matrix SSSS Recovery Key into 4-character groups separated by spaces.
pub fn format_recovery_key(input: &str) -> String {
    let cleaned: String = input
        .chars()
        .filter(|c| !c.is_whitespace() && *c != '-')
        .collect();
    cleaned
        .as_bytes()
        .chunks(4)
        .filter_map(|chunk| std::str::from_utf8(chunk).ok())
        .collect::<Vec<_>>()
        .join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_and_formats_matrix_recovery_key() {
        let valid = "EsT9 2xK4 mN7p Qr3s Tv6w Xy9z Ab2c De5f Gh8j Km3n Pq6r St9u";
        let cleaned = validate_recovery_key(valid).expect("should be valid");
        assert_eq!(cleaned.len(), 48);
        assert_eq!(format_recovery_key(&cleaned), valid);
    }

    #[test]
    fn rejects_invalid_prefix_length_and_chars() {
        assert_eq!(validate_recovery_key("   "), Err(RecoveryKeyError::Empty));
        assert_eq!(
            validate_recovery_key("Xx123456789012345678901234567890123456789012345678"),
            Err(RecoveryKeyError::InvalidPrefix)
        );
        assert_eq!(
            validate_recovery_key("Es12345"),
            Err(RecoveryKeyError::InvalidLength { len: 7 })
        );
        // '0' is not in Base58
        assert_eq!(
            validate_recovery_key("Es0123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkl"),
            Err(RecoveryKeyError::InvalidCharacter { ch: '0' })
        );
    }
}
