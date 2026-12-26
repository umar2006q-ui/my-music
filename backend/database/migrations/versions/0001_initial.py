"""initial"""

import sqlalchemy as sa
from alembic import op


revision = '0001'
down_revision = None
branch_labels = None
depends_on = None


def upgrade() -> None:

    op.create_table('channels',
    sa.Column('id', sa.BigInteger(), autoincrement=False, nullable=False),
    sa.Column('access_hash', sa.BigInteger(), nullable=False),
    sa.Column('title', sa.String(length=512), nullable=False),
    sa.Column('status', sa.String(length=16), nullable=False),
    sa.Column('last_message_id', sa.BigInteger(), nullable=False),
    sa.Column('scanned', sa.Integer(), nullable=False),
    sa.Column('last_sync_at', sa.DateTime(timezone=True), nullable=True),
    sa.PrimaryKeyConstraint('id')
    )
    op.create_table('counters',
    sa.Column('name', sa.String(length=32), nullable=False),
    sa.Column('value', sa.BigInteger(), nullable=False),
    sa.PrimaryKeyConstraint('name')
    )
    op.create_table('devices',
    sa.Column('id', sa.Integer(), nullable=False),
    sa.Column('name', sa.String(length=128), nullable=False),
    sa.Column('token_hash', sa.String(length=64), nullable=False),
    sa.Column('revoked', sa.Boolean(), nullable=False),
    sa.Column('created_at', sa.DateTime(timezone=True), nullable=False),
    sa.Column('last_seen_at', sa.DateTime(timezone=True), nullable=False),
    sa.Column('last_sync_at', sa.DateTime(timezone=True), nullable=True),
    sa.Column('cursor', sa.BigInteger(), nullable=False),
    sa.Column('free_bytes', sa.BigInteger(), nullable=False),
    sa.Column('total_bytes', sa.BigInteger(), nullable=False),
    sa.Column('paused_low_storage', sa.Boolean(), nullable=False),
    sa.PrimaryKeyConstraint('id'),
    sa.UniqueConstraint('token_hash')
    )
    op.create_table('error_logs',
    sa.Column('id', sa.Integer(), nullable=False),
    sa.Column('created_at', sa.DateTime(timezone=True), nullable=False),
    sa.Column('source', sa.String(length=64), nullable=False),
    sa.Column('message', sa.Text(), nullable=False),
    sa.PrimaryKeyConstraint('id')
    )
    op.create_table('music',
    sa.Column('id', sa.Integer(), nullable=False),
    sa.Column('channel_id', sa.BigInteger(), nullable=False),
    sa.Column('message_id', sa.BigInteger(), nullable=False),
    sa.Column('document_id', sa.BigInteger(), nullable=False),
    sa.Column('filename', sa.String(length=512), nullable=False),
    sa.Column('title', sa.String(length=512), nullable=False),
    sa.Column('artist', sa.String(length=512), nullable=False),
    sa.Column('album', sa.String(length=512), nullable=False),
    sa.Column('duration', sa.Float(), nullable=False),
    sa.Column('format', sa.String(length=8), nullable=False),
    sa.Column('mime_type', sa.String(length=128), nullable=False),
    sa.Column('file_size', sa.BigInteger(), nullable=False),
    sa.Column('sha256', sa.String(length=64), nullable=True),
    sa.Column('published_at', sa.DateTime(timezone=True), nullable=False),
    sa.Column('processing_status', sa.String(length=16), nullable=False),
    sa.Column('download_status', sa.String(length=16), nullable=False),
    sa.Column('path', sa.String(length=256), nullable=True),
    sa.Column('live', sa.Boolean(), nullable=False),
    sa.Column('metadata_edited', sa.Boolean(), nullable=False),
    sa.Column('search_text', sa.Text(), nullable=False),
    sa.Column('attempts', sa.Integer(), nullable=False),
    sa.Column('next_attempt_at', sa.DateTime(timezone=True), nullable=False),
    sa.Column('error', sa.Text(), nullable=True),
    sa.Column('revision', sa.BigInteger(), nullable=False),
    sa.Column('created_at', sa.DateTime(timezone=True), nullable=False),
    sa.Column('synced_at', sa.DateTime(timezone=True), nullable=True),
    sa.PrimaryKeyConstraint('id'),
    sa.UniqueConstraint('channel_id', 'message_id', 'document_id', name='uq_music_source')
    )
    with op.batch_alter_table('music', schema=None) as batch_op:
        batch_op.create_index('ix_music_album', ['album'], unique=False)
        batch_op.create_index('ix_music_artist', ['artist'], unique=False)
        batch_op.create_index('ix_music_queue', ['download_status', 'next_attempt_at'], unique=False)
        batch_op.create_index(batch_op.f('ix_music_revision'), ['revision'], unique=False)
        batch_op.create_index('ix_music_status_published', ['processing_status', 'published_at'], unique=False)
        batch_op.create_index('uq_music_ready_sha256', ['sha256'], unique=True, sqlite_where=sa.text("processing_status = 'ready'"), postgresql_where=sa.text("processing_status = 'ready'"))

    op.create_table('settings',
    sa.Column('key', sa.String(length=64), nullable=False),
    sa.Column('value', sa.Text(), nullable=False),
    sa.PrimaryKeyConstraint('key')
    )
    op.create_table('device_files',
    sa.Column('device_id', sa.Integer(), nullable=False),
    sa.Column('music_id', sa.Integer(), nullable=False),
    sa.Column('acknowledged_at', sa.DateTime(timezone=True), nullable=False),
    sa.ForeignKeyConstraint(['device_id'], ['devices.id'], ondelete='CASCADE'),
    sa.ForeignKeyConstraint(['music_id'], ['music.id'], ondelete='CASCADE'),
    sa.PrimaryKeyConstraint('device_id', 'music_id')
    )
    with op.batch_alter_table('device_files', schema=None) as batch_op:
        batch_op.create_index(batch_op.f('ix_device_files_music_id'), ['music_id'], unique=False)




def downgrade() -> None:

    with op.batch_alter_table('device_files', schema=None) as batch_op:
        batch_op.drop_index(batch_op.f('ix_device_files_music_id'))

    op.drop_table('device_files')
    op.drop_table('settings')
    with op.batch_alter_table('music', schema=None) as batch_op:
        batch_op.drop_index('uq_music_ready_sha256', sqlite_where=sa.text("processing_status = 'ready'"), postgresql_where=sa.text("processing_status = 'ready'"))
        batch_op.drop_index('ix_music_status_published')
        batch_op.drop_index(batch_op.f('ix_music_revision'))
        batch_op.drop_index('ix_music_queue')
        batch_op.drop_index('ix_music_artist')
        batch_op.drop_index('ix_music_album')

    op.drop_table('music')
    op.drop_table('error_logs')
    op.drop_table('devices')
    op.drop_table('counters')
    op.drop_table('channels')

