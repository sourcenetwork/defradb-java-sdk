# Architecture

The DefraDB Java SDK embeds a DefraDB node in the host process. Calls cross two native boundaries before reaching DefraDB:

```text
Java application
    │  source.defra API
    ▼
Java SDK
    │  JNI
    ▼
libnativewrapper
    │  C API (defra.h)
    ▼
libdefradb
    │
    ▼
defradb.rs
```

## Components

- `src/main/java/source/defra` contains the public Java API and native method declarations. `DefraNode` owns the native node handle and is the primary entry point; `DefraTransaction` and `DefraCollection` route the same calls through a transaction or a chosen collection.
- `src/main/c/nativewrapper.c` adapts JNI calls and Java objects to the defradb.rs C API. Each `defra_*` call takes an options struct by value and a single target handle that names either a node or a transaction, so most natives are shared between `DefraNode` and `DefraTransaction`. Results come back as a `DefraResult` (status, error, value) that the wrapper copies into Java and frees.
- `src/main/c/defra.h` is generated at build time by `cbindgen` from defradb.rs's `crates/entry-points/ffi` crate. It is not tracked.
- `libnativewrapper` is compiled by `src/main/c/build.sh` for macOS, Linux, or each supported Android ABI.
- `libdefradb` is the `ffi` crate's library (`libffi`), built by Cargo from the companion [defradb.rs repository](https://github.com/sourcenetwork/defradb.rs) and renamed when staged.
- `build-linux.gradle` and `build-macos.gradle` package Java classes, runtime dependencies, and the platform's shared libraries into a JAR.
- `build-android.gradle` packages Java classes and per-ABI shared libraries into an AAR. It also compiles `src/android`: `DefraProximity`, the Bluetooth LE radio, and the manifest declaring its permissions and foreground service, which the desktop JARs leave out.

## Callbacks

Some calls hand DefraDB a C callback: asynchronous queries, remote signers (`DefraRemoteSigner`), replication filters (`DefraReplicationFilter`), peer keyrings (`DefraPeerKeyring`) and link hosts (`DefraLinkHost`). DefraDB invokes them on its own threads.

- DefraDB receives numeric handles, never Java references. `NativeCallbacks` keeps the registries that map a handle back to its future, signer, or filter.
- The wrapper attaches a DefraDB thread to the JVM as a daemon on its first callback, and a thread-specific key detaches it as the thread exits. A node's worker threads end when it closes, and Android aborts the process if an attached thread exits.
- No DefraDB thread waits for Java code. Query results are delivered to a future on an SDK thread. Remote signing uses defradb.rs's asynchronous signer form: the wrapper returns immediately, the Java signer runs on an SDK thread, and its signature is handed back with `defra_remote_sign_complete`.
- A registered remote signer stays referenced for the life of the process, because nodes keep signing through it after its identity handles are freed.
- A link host's callbacks run on DefraDB's network thread, which never waits: the host only queues each request for its own threads (`DefraProximity` opens channels on a pool and moves bytes with a reader and a writer thread per channel, its send queue bounded in bytes). The host names each link with a handle of its own and reports what its radio does through `DefraLinkEvents`, whose calls copy their arguments and return at once.

## Runtime lifecycle

Constructing `DefraNode` creates an embedded native node and retains its native handle. The node also owns a background dispatcher for subscription and event callbacks. It queues events per subscription, and one thread at a time works through each queue, so a callback gets its events in order and never overlaps itself, while a slow one does not hold up other subscriptions. Calling `DefraNode.close()` stops that dispatcher, detaches its link host (which stops the radio first, so nothing it reports reaches a closed node), releases the native node, and releases its replication filter, keyring and link host, so applications must close every node they create.

Native libraries are loaded from the packaged artifact by `NativeLoader`. Linux builds locate the paired shared objects beside one another through an `$ORIGIN` runtime search path; macOS uses `@loader_path` and `.dylib` libraries; Android selects libraries from the device ABI directory in the AAR. `JNI_OnLoad` registers every native method and caches the classes the wrapper builds, so a mismatch between the Java declarations and the wrapper fails at load time.

## Source compatibility

The header the wrapper is compiled against and the library it links both come from a particular defradb.rs checkout. Changes to the defradb.rs C API may require corresponding wrapper and Java changes, so build and test the SDK against the defradb.rs revision that the application will use.
