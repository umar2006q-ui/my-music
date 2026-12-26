from alembic import context
from sqlalchemy import create_engine, pool

from backend.database.models import Base, UtcDateTime

url = context.config.get_main_option("sqlalchemy.url")
engine = create_engine(url, poolclass=pool.NullPool)
with engine.connect() as connection:
    context.configure(
        connection=connection,
        target_metadata=Base.metadata,
        render_item=lambda kind, obj, _: "sa.DateTime(timezone=True)" if isinstance(obj, UtcDateTime) else False,
        render_as_batch=connection.dialect.name == "sqlite",
    )
    with context.begin_transaction():
        context.run_migrations()
