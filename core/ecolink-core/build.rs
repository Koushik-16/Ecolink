/// Protocol messages the apps use directly.
const RECORDS: [&str; 27] = [
    "ClipboardItem",
    "NotificationInfo",
    "NotificationButton",
    "NotificationInput",
    "NowPlayingInfo",
    "PlayerCommand",
    "CallsInfo",
    "CallInfo",
    "CallRoute",
    "CallInput",
    "PhoneBookInfo",
    "ContactInfo",
    "RecentCallInfo",
    "PointerInput",
    "SmsThreads",
    "SmsThread",
    "SmsRequest",
    "SmsPage",
    "SmsMessage",
    "SmsSend",
    "SmsResult",
    "StreamOptions",
    "CameraOptions",
    "StreamInfo",
    "FolderPage",
    "FileEntry",
    "DeviceStatus",
];

fn main() -> Result<(), Box<dyn std::error::Error>> {
    println!("cargo:rerun-if-changed=../proto/ecolink.proto");
    // protox is a pure-Rust protoc, so no extra tool has to be installed.
    let descriptors = protox::compile(["ecolink.proto"], ["../proto"])?;
    let mut config = prost_build::Config::new();
    for record in RECORDS {
        config.type_attribute(format!(".ecolink.v1.{record}"), "#[derive(uniffi::Record)]");
    }
    for choice in ["AppMessage.feature_message", "StreamControl.stream_action"] {
        config.type_attribute(format!(".ecolink.v1.{choice}"), "#[derive(uniffi::Enum)]");
    }
    config.compile_fds(descriptors)?;
    Ok(())
}
