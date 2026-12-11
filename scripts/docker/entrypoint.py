"""Validate runtime credentials before starting a single application process."""
from app.core.config import Settings


def main() -> None:
    settings = Settings()
    if len(settings.secret_key) < 32 or settings.secret_key == "flame-contractor-dev-secret-change-me":
        raise SystemExit("Set FLAME_SECRET_KEY to a random value of at least 32 characters in the mounted .env file.")

    import uvicorn
    from app.main import create_app

    # Docker's isolated network requires this listener; Compose publishes only on host loopback.
    config = uvicorn.Config(
        create_app(settings=settings),
        host="0.0.0.0",
        port=8000,
        timeout_graceful_shutdown=50,
        access_log=False,
    )
    uvicorn.Server(config).run()


if __name__ == "__main__":
    main()
