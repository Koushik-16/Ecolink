//! Lets a paired device look through the files this device shares.

use std::sync::Arc;

use quinn::{Connection, RecvStream, SendStream};

use crate::node::{Inner, lock};
use crate::proto::browse_request::Request;
use crate::proto::browse_response::Response;
use crate::proto::stream_header::Content;
use crate::proto::{BrowseRequest, BrowseResponse, FolderPage, StreamHeader};
use crate::{CoreError, FileSource, transfer, wire};

const MAX_PAGE: u32 = 500;
const MAX_READ: u32 = 1024 * 1024;

#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum FileProviderError {
    #[error("not_found")]
    NotFound,
    #[error("not_allowed")]
    NotAllowed,
    #[error("unsupported")]
    Unsupported,
    #[error("{reason}")]
    Failed { reason: String },
}

impl From<uniffi::UnexpectedUniFFICallbackError> for FileProviderError {
    fn from(error: uniffi::UnexpectedUniFFICallbackError) -> Self {
        Self::Failed { reason: error.reason }
    }
}

/// The files of this device, provided by the app. Called on background threads.
/// Must check every id, because it comes from another device.
#[uniffi::export(with_foreign)]
pub trait FileProvider: Send + Sync {
    /// The top level has the folder id "".
    fn list(&self, folder: String, offset: u32, limit: u32) -> Result<FolderPage, FileProviderError>;
    /// A JPEG or PNG whose longest side has about `size` pixels.
    fn thumbnail(&self, id: String, size: u32) -> Result<Vec<u8>, FileProviderError>;
    fn open(&self, id: String) -> Result<FileSource, FileProviderError>;
    fn delete(&self, id: String) -> Result<(), FileProviderError>;
    /// `length` bytes from `offset` on, fewer only at the end of the file.
    fn read(&self, id: String, offset: u64, length: u32) -> Result<Vec<u8>, FileProviderError>;
}

/// Asks another device and waits for its answer.
pub(crate) async fn ask(connection: Connection, request: Request) -> Result<Response, CoreError> {
    let lost = |_| CoreError::ConnectionLost;
    let (mut send, mut receive) =
        connection.open_bi().await.map_err(|_| CoreError::ConnectionLost)?;
    let browse = BrowseRequest { request: Some(request) };
    let header = StreamHeader { content: Some(Content::Browse(browse)) };
    wire::send_frame(&mut send, &header).await.map_err(lost)?;
    let _ = send.finish();
    let answer: BrowseResponse =
        wire::receive_frame(&mut receive, wire::MAX_LARGE_FRAME).await.map_err(lost)?;
    match answer.response {
        Some(Response::Error(reason)) => Err(CoreError::File { reason }),
        Some(response) => Ok(response),
        None => Err(CoreError::File { reason: "unsupported".into() }),
    }
}

pub(crate) async fn answer(
    inner: Arc<Inner>,
    device_id: String,
    request: BrowseRequest,
    mut send: SendStream,
    _receive: RecvStream,
) {
    let worker = inner.clone();
    // The app reads its media database or disk here, which can block.
    let result = tokio::task::spawn_blocking(move || handle(&worker, device_id, request)).await;
    let response = match result {
        Ok(Ok(response)) => response,
        Ok(Err(error)) => Response::Error(error.to_string()),
        Err(_) => Response::Error("the request failed".into()),
    };
    let _ = wire::send_frame(&mut send, &BrowseResponse { response: Some(response) }).await;
    let _ = send.finish();
}

fn handle(inner: &Arc<Inner>, device_id: String, request: BrowseRequest) -> Result<Response, FileProviderError> {
    let provider = lock(&inner.file_provider).clone().ok_or(FileProviderError::Unsupported)?;
    match request.request.ok_or(FileProviderError::Unsupported)? {
        Request::List(list) => {
            provider.list(list.folder, list.offset, list.limit.clamp(1, MAX_PAGE)).map(Response::Page)
        }
        Request::Thumbnail(wanted) => {
            provider.thumbnail(wanted.id, wanted.size.clamp(32, 1024)).map(Response::Data)
        }
        Request::Fetch(id) => {
            let source = provider.open(id)?;
            transfer::send_file(inner, device_id, source)
                .map_err(|e| FileProviderError::Failed { reason: e.to_string() })?;
            Ok(Response::Done(true))
        }
        Request::Delete(id) => provider.delete(id).map(|()| Response::Done(true)),
        Request::Read(part) => provider.read(part.id, part.offset, part.length.min(MAX_READ)).map(Response::Data),
    }
}
