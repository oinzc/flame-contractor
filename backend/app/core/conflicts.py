from fastapi import HTTPException
from fastapi.responses import JSONResponse


class DeletionConflict(HTTPException):
    """保留旧客户端的字符串 detail，并在顶层提供可操作的冲突原因。"""

    def __init__(self, detail: str, code: str, references: dict[str, int] | None = None):
        super().__init__(status_code=409, detail=detail)
        self.code = code
        self.references = references

    def response(self) -> JSONResponse:
        content = {"detail": self.detail, "code": self.code}
        if self.references is not None:
            content["references"] = self.references
        return JSONResponse(status_code=409, content=content)
