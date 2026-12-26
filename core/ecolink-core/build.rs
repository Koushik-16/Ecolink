fn main() -> Result<(), Box<dyn std::error::Error>> {
    println!("cargo:rerun-if-changed=../proto/ecolink.proto");
    // protox is a pure-Rust protoc, so no extra tool has to be installed.
    let descriptors = protox::compile(["ecolink.proto"], ["../proto"])?;
    prost_build::compile_fds(descriptors)?;
    Ok(())
}
