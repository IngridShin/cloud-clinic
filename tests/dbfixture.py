"""Utilities for this harness's OWN TEMPORARY database only."""

import os, subprocess


def args():
    if os.environ.get("CLINIC_DISPOSABLE") != "1":
        raise RuntimeError("Requires tests/local-mysql.sh private DB")
    return [
        os.environ.get("MYSQL", "mysql"),
        "--no-defaults",
        "--protocol=TCP",
        "-h127.0.0.1",
        "-P" + os.environ.get("CLINIC_TEST_DB_PORT", "33317"),
        "-uclinic",
        "--batch",
        "--raw",
        "--skip-column-names",
        "--unbuffered",
        "cloud_clinic",
    ]


def env():
    return {**os.environ, "MYSQL_PWD": os.environ["CLINIC_DB_PASSWORD"]}


def sql(query):
    return subprocess.run(
        args() + ["-e", query], env=env(), check=True, stdout=subprocess.PIPE, text=True
    ).stdout.strip()
