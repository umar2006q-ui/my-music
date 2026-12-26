"""lyrics

Revision ID: 0002
Revises: 0001
"""
import sqlalchemy as sa
from alembic import op

import backend.database.models

revision = '0002'
down_revision = '0001'
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column('music', sa.Column('lyrics_version', sa.Integer(), nullable=False, server_default='0'))
    op.create_table('lyrics',
    sa.Column('music_id', sa.Integer(), nullable=False),
    sa.Column('status', sa.String(length=16), nullable=False),
    sa.Column('source', sa.String(length=16), nullable=False),
    sa.Column('language', sa.String(length=32), nullable=False),
    sa.Column('text', sa.Text(), nullable=False),
    sa.Column('attempts', sa.Integer(), nullable=False),
    sa.Column('next_attempt_at', backend.database.models.UtcDateTime(timezone=True), nullable=False),
    sa.Column('error', sa.Text(), nullable=True),
    sa.ForeignKeyConstraint(['music_id'], ['music.id'], ondelete='CASCADE'),
    sa.PrimaryKeyConstraint('music_id')
    )


def downgrade() -> None:
    op.drop_table('lyrics')
    op.drop_column('music', 'lyrics_version')
