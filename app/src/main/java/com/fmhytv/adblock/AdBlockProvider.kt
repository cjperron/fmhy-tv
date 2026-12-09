package com.fmhytv.adblock

import android.content.Context

/**
 * Punto único de creación del motor de bloqueo.
 *
 * ## Fase 2: núcleo en Rust (adblock-rust + UniFFI)
 * 1. Crear un crate `fmhy-adblock` (`crate-type = ["cdylib"]`) que envuelva `adblock::Engine`
 *    y exponga vía UniFFI algo como:
 *    ```rust
 *    #[uniffi::export] fn new_engine(filter_lists: Vec<String>) -> Arc<AdblockEngine>;
 *    #[uniffi::export] impl AdblockEngine {
 *        fn check(&self, url: String, source_url: String, request_type: String) -> bool;
 *    }
 *    ```
 * 2. Compilar con `cargo ndk -t arm64-v8a -t armeabi-v7a -o app/src/main/jniLibs build --release`.
 * 3. Generar los bindings Kotlin con `uniffi-bindgen generate --language kotlin` y añadir
 *    `net.java.dev.jna:jna:<versión>@aar` como dependencia.
 * 4. Implementar `RustAdBlockEngine : AdBlockEngine` delegando [AdBlockEngine.shouldBlock] en
 *    `check(url, sourceUrl, type.adblockName)` y devolverlo aquí (con fallback a [HostSetAdBlockEngine]
 *    si `System.loadLibrary` falla).
 */
object AdBlockProvider {
    fun create(context: Context): AdBlockEngine = HostSetAdBlockEngine(context)
}
