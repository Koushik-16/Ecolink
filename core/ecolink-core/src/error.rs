#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum CoreError {
    #[error("this is not an EcoLink pairing code")]
    InvalidCode,
    #[error("the pairing code was made by a different version of EcoLink")]
    UnsupportedVersion,
    #[error("this code belongs to this device")]
    OwnCode,
    #[error("the other device could not be reached")]
    Unreachable,
    #[error("the pairing code has expired or was already used")]
    CodeExpired,
    #[error("the other device rejected the pairing code")]
    Rejected,
    /// The other device runs a version before 0.3 and already has a PC.
    #[error("the other device needs a newer version to have several PCs")]
    SecondPc,
    #[error("the connection was lost during pairing")]
    ConnectionLost,
    #[error("the saved device keys are damaged")]
    InvalidIdentity,
    #[error("the saved device list is damaged")]
    InvalidPeers,
    #[error("the database key does not fit this database")]
    WrongDatabaseKey,
    #[error("the database could not be used: {reason}")]
    Database { reason: String },
    #[error("no local network connection")]
    NoNetwork,
    #[error("the network could not be opened: {reason}")]
    Network { reason: String },
    #[error("EcoLink is stopped")]
    Stopped,
    #[error("this device is not paired")]
    NotPaired,
    #[error("the device is not connected")]
    NotConnected,
    #[error("the message is too large")]
    TooLarge,
    #[error("the file could not be used: {reason}")]
    File { reason: String },
}
