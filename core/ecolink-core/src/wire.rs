use prost::Message;
use quinn::{RecvStream, SendStream};

use crate::proto::{Envelope, envelope::Body};

/// Control messages are small; anything larger is an error or an attack.
const MAX_FRAME: usize = 64 * 1024;

#[derive(Debug, thiserror::Error)]
pub(crate) enum WireError {
    #[error("the stream ended")]
    Closed,
    #[error("the other device sent an invalid message")]
    Invalid,
}

pub(crate) async fn send(stream: &mut SendStream, body: Body) -> Result<(), WireError> {
    let payload = Envelope { body: Some(body) }.encode_to_vec();
    let mut frame = Vec::with_capacity(payload.len() + 4);
    frame.extend_from_slice(&(payload.len() as u32).to_be_bytes());
    frame.extend_from_slice(&payload);
    stream.write_all(&frame).await.map_err(|_| WireError::Closed)
}

/// Returns `None` for messages this version does not know.
pub(crate) async fn receive(stream: &mut RecvStream) -> Result<Option<Body>, WireError> {
    let mut length = [0u8; 4];
    stream.read_exact(&mut length).await.map_err(|_| WireError::Closed)?;
    let length = u32::from_be_bytes(length) as usize;
    if length > MAX_FRAME {
        return Err(WireError::Invalid);
    }
    let mut payload = vec![0u8; length];
    stream.read_exact(&mut payload).await.map_err(|_| WireError::Closed)?;
    Ok(Envelope::decode(payload.as_slice()).map_err(|_| WireError::Invalid)?.body)
}
