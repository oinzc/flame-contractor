from alembic import command
from alembic.config import Config
from alembic.script import ScriptDirectory
from sqlalchemy import inspect

from app.core.database import build_engine
from app.core.migrations import BACKEND_ROOT, run_migrations


EXPECTED_INDEXES = {
    "send_job": {
        ("account_id", "updated_at", "created_at", "id"),
        ("account_id", "business_date", "status"),
        ("template_id",),
    },
    "send_attempt": {("artifact_ref",), ("status", "job_id")},
    "contract_target": {("account_id", "deleted_at", "enabled"), ("template_id",)},
    "scan_task": {("account_id", "updated_at")},
    "identity_hydration_task": {("account_id", "updated_at")},
    "send_schedule": {("status", "business_date", "scheduled_at")},
    "auth_session": {("user_id", "revoked_at", "created_at"), ("expires_at",)},
}


def test_index_migration_upgrades_existing_database_and_skips_current_head(settings, monkeypatch):
    config = Config(str(BACKEND_ROOT / "alembic.ini"))
    config.set_main_option("script_location", str(BACKEND_ROOT / "alembic"))
    config.set_main_option("sqlalchemy.url", settings.database_url)
    command.upgrade(config, "a1b2c3d4e5f6")
    engine = build_engine(settings.database_url)
    try:
        run_migrations(settings.database_url)
        db = inspect(engine)
        for table, expected in EXPECTED_INDEXES.items():
            assert expected <= {tuple(index["column_names"]) for index in db.get_indexes(table)}
        artifact_index = next(
            index for index in db.get_indexes("send_attempt") if index["column_names"] == ["artifact_ref"]
        )
        assert str(artifact_index["dialect_options"]["sqlite_where"]) == "artifact_ref IS NOT NULL"
        with engine.connect() as connection:
            revision = connection.exec_driver_sql("SELECT version_num FROM alembic_version").scalar_one()
        assert revision == ScriptDirectory.from_config(config).get_current_head()

        def unexpected_upgrade(*args, **kwargs):
            raise AssertionError("数据库已在当前 head，启动无需再次运行 Alembic 升级")

        monkeypatch.setattr(command, "upgrade", unexpected_upgrade)
        run_migrations(settings.database_url)
    finally:
        engine.dispose()


def test_sqlite_connections_set_pragmas_without_repeating_wal(settings):
    engine = build_engine(settings.database_url)
    try:
        with engine.connect() as first, engine.connect() as second:
            for connection in (first, second):
                for name, expected in {
                    "journal_mode": "wal",
                    "synchronous": 2,
                    "foreign_keys": 1,
                    "busy_timeout": 15000,
                    "cache_size": -32000,
                    "temp_store": 2,
                    "mmap_size": 134217728,
                }.items():
                    assert connection.exec_driver_sql(f"PRAGMA {name}").scalar_one() == expected
    finally:
        engine.dispose()
