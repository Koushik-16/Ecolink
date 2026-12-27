use prost::Message;
use quinn::{RecvStream, SendStream};

use crate::proto::{Envelope, envelope::Body};

/// Control messages are small; anything larger is an error or an attack.
pub(crate) const MAX_CONTROL_FRAME: usize = 64 * 1024;
/// Limit for messages with pictures, which have their own stream.
pub(crate) const MAX_LARGE_FRAME: usize = 32 * 1024 * 1024;

#[derive(Debug, thiserror::Error)]
pub(crate) enum WireError {
    #[error("the stream ended")]
    Closed,
    #[error("the other device sent an invalid message")]
    Invalid,
}

pub(crate) fn frame(message: &impl Message) -> Vec<u8> {
    let mut frame = vec![0; 4];
    message.encode(&mut frame).expect("a Vec grows as needed");
    let length = (frame.len() - 4) as u32;
    frame[..4].copy_from_slice(&length.to_be_bytes());
    frame
}

pub(crate) async fn send_frame(stream: &mut SendStream, message: &impl Message) -> Result<(), WireError> {
    stream.write_all(&frame(message)).await.map_err(|_| WireError::Closed)
}

pub(crate) async fn receive_frame<M: Message + Default>(
    stream: &mut RecvStream,
    limit: usize,
) -> Result<M, WireError> {
    let mut length = [0u8; 4];
    stream.read_exact(&mut length).await.map_err(|_| WireError::Closed)?;
    let length = u32::from_be_bytes(length) as usize;
    if length > limit {
        return Err(WireError::Invalid);
    }
    // Takes memory for what has arrived, not for what was announced.
    let mut payload = Vec::with_capacity(length.min(MAX_CONTROL_FRAME));
    while payload.len() < length {
        let chunk = stream.read_chunk(length - payload.len(), true).await;
        payload.extend_from_slice(&chunk.ok().flatten().ok_or(WireError::Closed)?.bytes);
    }
    M::decode(payload.as_slice()).map_err(|_| WireError::Invalid)
}

pub(crate) async fn send(stream: &mut SendStream, body: Body) -> Result<(), WireError> {
    send_frame(stream, &Envelope { body: Some(body) }).await
}

/// Returns `None` for messages this version does not know.
pub(crate) async fn receive(stream: &mut RecvStream) -> Result<Option<Body>, WireError> {
    Ok(receive_frame::<Envelope>(stream, MAX_CONTROL_FRAME).await?.body)
}
