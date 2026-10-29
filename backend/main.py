from contextlib import asynccontextmanager

from fastapi import FastAPI, Request, HTTPException
from fastapi.responses import JSONResponse
from fastapi.exceptions import RequestValidationError
from firebase_admin import delete_app
from firebase_admin.exceptions import FirebaseError
from google.api_core.exceptions import GoogleAPICallError, RetryError
from google.auth.exceptions import GoogleAuthError
from uuid import uuid4

from backend.config import Settings
from backend.database import connect
from backend.routers import health, officers, users, banking


@asynccontextmanager
async def lifespan(app: FastAPI):
    app.state.settings = Settings.from_env()
    app.state.firebase_app, app.state.db = connect(app.state.settings)
    try:
        yield
    finally:
        app.state.db.close()
        delete_app(app.state.firebase_app)


app = FastAPI(title="MoneBank API", lifespan=lifespan)


def error_response(status, code):
    return JSONResponse(
        status_code=status,
        content={"code": code, "requestId": uuid4().hex},
        headers={"Cache-Control": "no-store"},
    )


@app.exception_handler(HTTPException)
async def http_error(request, error):
    response = error_response(error.status_code, str(error.detail))
    response.headers.update(error.headers or {})
    return response


@app.exception_handler(RequestValidationError)
async def validation_error(request, error):
    # Pydantic's default error body includes input, which can contain passwords.
    return error_response(422, "INVALID_REQUEST")


@app.exception_handler(FirebaseError)
@app.exception_handler(GoogleAPICallError)
@app.exception_handler(RetryError)
@app.exception_handler(GoogleAuthError)
async def dependency_error(request, error):
    return error_response(503, "DEPENDENCY_UNAVAILABLE_RETRY_SAME_REQUEST")


@app.middleware("http")
async def prevent_profile_cache(request: Request, call_next):
    response = await call_next(request)
    response.headers["Cache-Control"] = "no-store"
    return response


app.include_router(health.router)
app.include_router(users.router)
app.include_router(officers.router)
app.include_router(officers.business)
app.include_router(banking.router)
app.include_router(banking.money)
