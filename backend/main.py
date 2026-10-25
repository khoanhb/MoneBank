from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from firebase_admin import delete_app

from backend.config import Settings
from backend.database import connect
from backend.routers import health, officers, users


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


@app.middleware("http")
async def prevent_profile_cache(request: Request, call_next):
    response = await call_next(request)
    response.headers["Cache-Control"] = "no-store"
    return response


app.include_router(health.router)
app.include_router(users.router)
app.include_router(officers.router)
