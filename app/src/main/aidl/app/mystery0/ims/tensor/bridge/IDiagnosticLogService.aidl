package app.mystery0.ims.tensor.bridge;

import app.mystery0.ims.tensor.bridge.IDiagnosticStreamCallback;

interface IDiagnosticLogService {
    void collectDiagnostic(int targetId, IDiagnosticStreamCallback callback) = 1;
    // Shizuku UserService 标准销毁事务码，unbindUserService(..., remove = true) 时由框架触发。
    void destroy() = 16777114;
}
