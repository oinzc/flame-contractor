"""Add indexes for backend queries and crash recovery.

Revision ID: b3c8f4a126d0
Revises: a1b2c3d4e5f6
"""

from alembic import op
from sqlalchemy import text

revision = "b3c8f4a126d0"
down_revision = "a1b2c3d4e5f6"
branch_labels = None
depends_on = None

_INDEXES = (
    ("send_job", "ix_send_job_account_updated_created_id", ("account_id", "updated_at", "created_at", "id")),
    ("send_job", "ix_send_job_account_date_status", ("account_id", "business_date", "status")),
    ("send_job", "ix_send_job_template_id", ("template_id",)),
    ("send_attempt", "ix_send_attempt_artifact_ref", ("artifact_ref",)),
    ("send_attempt", "ix_send_attempt_status_job", ("status", "job_id")),
    ("contract_target", "ix_contract_target_account_deleted_enabled", ("account_id", "deleted_at", "enabled")),
    ("contract_target", "ix_contract_target_template_id", ("template_id",)),
    ("scan_task", "ix_scan_task_account_updated", ("account_id", "updated_at")),
    ("identity_hydration_task", "ix_identity_hydration_task_account_updated", ("account_id", "updated_at")),
    ("send_schedule", "ix_send_schedule_status_date_scheduled", ("status", "business_date", "scheduled_at")),
    ("auth_session", "ix_auth_session_user_revoked_created", ("user_id", "revoked_at", "created_at")),
    ("auth_session", "ix_auth_session_expires_at", ("expires_at",)),
)


def upgrade() -> None:
    for table, name, columns in _INDEXES:
        kwargs = {"sqlite_where": text("artifact_ref IS NOT NULL")} if columns == ("artifact_ref",) else {}
        op.create_index(name, table, list(columns), if_not_exists=True, **kwargs)


def downgrade() -> None:
    for table, name, _ in reversed(_INDEXES):
        op.drop_index(name, table_name=table, if_exists=True)
