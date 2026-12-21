#!/usr/bin/env python3
"""Compatibility entry point for the RAG backlog backfill tool.

The implementation lives in kb_backfill.py so it can be unit tested without
starting the CLI. Existing command lines remain valid.
"""

from kb_backfill import main


if __name__ == "__main__":
    raise SystemExit(main())
