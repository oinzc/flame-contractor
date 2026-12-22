from pathlib import Path
import sqlite3
import sys
from contextlib import closing

from sqlalchemy.engine import make_url


def _backend_root() -> Path:
    if getattr(sys, "frozen", False) and hasattr(sys, "_MEIPASS"):
        return Path(getattr(sys, "_MEIPASS")).resolve()
    return Path(__file__).resolve().parents[2]


BACKEND_ROOT = _backend_root()


def _sqlite_versions(database: Path) -> set[str]:
    if not database.is_file():
        return set()
    try:
        with closing(sqlite3.connect(f"{database.resolve().as_uri()}?mode=ro", uri=True)) as connection:
            return {row[0] for row in connection.execute("SELECT version_num FROM alembic_version")}
    except sqlite3.OperationalError:
        # An empty or legacy database still needs Alembic's normal setup.
        return set()


def run_migrations(database_url: str) -> None:
    """升级数据库到最新版本；空库时自动建表。"""
    url = make_url(database_url)
    versions: set[str] = set()
    if url.get_backend_name() == "sqlite" and url.database and url.database != ":memory:":
        database = Path(url.database)
        if url.query.get("uri") != "true":
            database.parent.mkdir(parents=True, exist_ok=True)
            versions = _sqlite_versions(database)

    from alembic.config import Config
    from alembic.script import ScriptDirectory

    root = _backend_root()
    config = Config(str(root / "alembic.ini"))
    config.set_main_option("script_location", str(root / "alembic"))
    if versions and versions == set(ScriptDirectory.from_config(config).get_heads()):
        return

    from alembic import command

    config.set_main_option("sqlalchemy.url", database_url.replace("%", "%%"))
    command.upgrade(config, "head")
