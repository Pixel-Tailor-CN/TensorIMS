package app.mystery0.ims.tensor.bridge;

interface IDiagnosticStreamCallback {
    void onChunk(in byte[] data);
    void onComplete(boolean truncated, int exitCode, String error);
}
