fn main() -> std::io::Result<()> {
    let protos = [
        "../../protos/common/events.proto",
        "../../protos/common/rpcmeta.proto",
        "../../protos/products/understanding/base/au_base.proto",
        "../../protos/products/understanding/ast/ast_service.proto",
    ];
    for p in &protos {
        println!("cargo:rerun-if-changed={p}");
    }
    prost_build::compile_protos(&protos, &["../../protos"])
}
