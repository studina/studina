"""Run real migration SQL in isolated PostgreSQL: python3 -m unittest scripts.tests.test_document_topic_cleanup -v."""

from pathlib import Path
import re
import shutil
import subprocess
import time
import unittest
import uuid


ROOT = Path(__file__).resolve().parents[2]
RESOURCE_TABLES = (
    "flashcard_cards", "quiz_questions", "true_false_statements", "open_questions",
)


def identifier(name):
    return str(uuid.uuid5(uuid.NAMESPACE_URL, "studina-document-cleanup-test/" + name))


def docker(*arguments, **options):
    return subprocess.run(["docker", *arguments], capture_output=True, text=True, timeout=30, **options)


@unittest.skipUnless(shutil.which("docker"), "Docker is required for PostgreSQL integration tests")
class DocumentTopicCleanupTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        migration = (ROOT / "scripts/directus-schema-migration.sh").read_text()
        match = re.search(
            r"(?ms)^-- BEGIN document_topic_cleanup\s*\n(.*?)^-- END document_topic_cleanup\s*$",
            migration,
        )
        if not match:
            raise AssertionError("Document cleanup SQL markers are missing from the real migration")
        cls.cleanup_sql = match.group(1)
        cls.container = "studina-topic-cleanup-test-" + uuid.uuid4().hex[:12]
        cls.addClassCleanup(docker, "rm", "--force", cls.container)
        docker("run", "--detach", "--rm", "--network", "none", "--name", cls.container,
               "--label", "com.studina.test=document-topic-cleanup",
               "--env", "POSTGRES_HOST_AUTH_METHOD=trust", "postgres:17", check=True)
        deadline = time.monotonic() + 30
        while True:
            ready = docker("exec", cls.container, "pg_isready", "-h", "127.0.0.1", "-U", "postgres")
            if ready.returncode == 0:
                break
            if time.monotonic() >= deadline:
                raise AssertionError("Disposable PostgreSQL did not become ready: " + ready.stderr)
            time.sleep(0.1)
        cls.sql("""
            CREATE TABLE topics (id uuid PRIMARY KEY);
            CREATE TABLE directus_files (id uuid PRIMARY KEY);
            CREATE TABLE file_topics (
                id uuid PRIMARY KEY,
                file_id uuid NOT NULL REFERENCES directus_files(id) ON DELETE CASCADE,
                topic_id uuid NOT NULL REFERENCES topics(id) ON DELETE CASCADE
            );
            CREATE TABLE user_topic_progress (
                id uuid PRIMARY KEY,
                topic_id uuid NOT NULL REFERENCES topics(id) ON DELETE CASCADE,
                total_attempts integer NOT NULL DEFAULT 0,
                unique_resources_seen integer NOT NULL DEFAULT 0,
                mastery_score real NOT NULL DEFAULT 0,
                last_seen_at timestamptz
            );
        """ + "\n".join(
            f"CREATE TABLE {table} (id uuid PRIMARY KEY, topic_id uuid NOT NULL "
            "REFERENCES topics(id) ON DELETE RESTRICT);"
            for table in RESOURCE_TABLES
        ))
        cls.sql(cls.cleanup_sql)

    @classmethod
    def psql_command(cls, application_name=None):
        command = ["docker", "exec", "--interactive"]
        if application_name:
            command += ["--env", "PGAPPNAME=" + application_name]
        return command + [
            cls.container, "psql", "--no-psqlrc", "--quiet", "--tuples-only",
            "--no-align", "--host", "127.0.0.1", "--username", "postgres", "--dbname", "postgres",
            "--set", "ON_ERROR_STOP=1",
        ]

    @classmethod
    def sql(cls, statement, check=True):
        result = subprocess.run(
            cls.psql_command(), input=statement, capture_output=True,
            text=True, timeout=20,
        )
        if check and result.returncode:
            raise AssertionError("PostgreSQL command failed:\n" + result.stderr)
        return result

    def setUp(self):
        self.sessions = []
        self.sql("TRUNCATE topics, directus_files CASCADE;")

    def tearDown(self):
        try:
            self.sql("""
                SELECT pg_terminate_backend(pid) FROM pg_stat_activity
                WHERE application_name LIKE 'studina-cleanup-%'
                  AND pid <> pg_backend_pid();
                DROP TRIGGER IF EXISTS zz_test_reject_delete ON directus_files;
                DROP FUNCTION IF EXISTS studina_test_reject_delete();
            """)
        finally:
            for session in self.sessions:
                try:
                    session.communicate(timeout=5)
                except subprocess.TimeoutExpired:
                    session.kill()
                    session.communicate(timeout=5)

    def insert(self, table, name, **fields):
        values = {"id": identifier(name), **fields}
        columns = ", ".join(values)
        literals = ", ".join("NULL" if value is None else "'" + str(value) + "'"
                             for value in values.values())
        self.sql(f"INSERT INTO {table} ({columns}) VALUES ({literals});")

    def associate(self, document, topic):
        self.insert("file_topics", document + "/" + topic,
                    file_id=identifier(document), topic_id=identifier(topic))

    def delete(self, document):
        self.sql(f"DELETE FROM directus_files WHERE id = '{identifier(document)}';")

    def assert_exists(self, table, name, expected=True):
        actual = self.sql(f"SELECT EXISTS (SELECT 1 FROM {table} "
                          f"WHERE id = '{identifier(name)}');").stdout.strip()
        self.assertEqual(actual, "t" if expected else "f", f"{table}: {name}")

    def linked_fixture(self, *documents):
        self.insert("topics", "topic")
        for document in documents or ("document",):
            self.insert("directus_files", document)
            self.associate(document, "topic")

    def start_session(self, statement, suffix):
        application_name = "studina-cleanup-" + suffix
        session = subprocess.Popen(
            self.psql_command(application_name), stdin=subprocess.PIPE,
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
        )
        self.sessions.append(session)
        session.stdin.write(statement + "\n")
        session.stdin.flush()
        return session, application_name

    def wait_for_session(self, name, condition):
        deadline = time.monotonic() + 10
        predicate = f"application_name = '{name}' AND {condition}"
        while self.sql(f"SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE {predicate});").stdout.strip() != "t":
            if time.monotonic() >= deadline:
                state = self.sql("SELECT application_name, state, wait_event_type, wait_event "
                                 "FROM pg_stat_activity WHERE application_name LIKE "
                                 "'studina-cleanup-%';").stdout
                self.fail(f"{name} did not reach {condition}\n{state}")
            time.sleep(0.05)

    def race(self, first_statement, second_statement):
        # Hold the first completed operation open until the competing delete blocks.
        first, first_name = self.start_session("BEGIN; " + first_statement, "first")
        self.wait_for_session(first_name, "state = 'idle in transaction'")
        second, second_name = self.start_session(second_statement + "\n\\q", "second")
        self.wait_for_session(second_name, "wait_event_type = 'Lock' AND wait_event = 'transactionid'")
        first.stdin.write("COMMIT;\n\\q\n")
        first.stdin.flush()
        for session in (first, second):
            stdout, stderr = session.communicate(timeout=15)
            self.assertEqual(session.returncode, 0, stdout + stderr)

    def test_idempotent_cleanup_deletes_exclusive_topic_and_zero_progress(self):
        self.sql(self.cleanup_sql)
        self.assertEqual(self.sql("SELECT count(*) FROM pg_trigger WHERE tgname = "
                                  "'studina_cleanup_document_topics';").stdout.strip(), "1")
        self.linked_fixture()
        self.insert("user_topic_progress", "baseline", topic_id=identifier("topic"))
        self.delete("document")
        self.assert_exists("directus_files", "document", False)
        self.assert_exists("topics", "topic", False)
        self.assert_exists("user_topic_progress", "baseline", False)
        self.assert_exists("file_topics", "document/topic", False)

    def test_shared_topic_survives_until_the_last_document_is_deleted(self):
        self.linked_fixture("document", "other-document")
        self.delete("document")
        self.assert_exists("topics", "topic")
        self.assert_exists("file_topics", "other-document/topic")
        self.delete("other-document")
        self.assert_exists("topics", "topic", False)

    def test_each_resource_or_progress_signal_preserves_the_topic(self):
        protections = [(table, {}) for table in RESOURCE_TABLES] + [
            ("user_topic_progress", {"total_attempts": 1}),
            ("user_topic_progress", {"unique_resources_seen": 1}),
            ("user_topic_progress", {"mastery_score": 0.25}),
            ("user_topic_progress", {"last_seen_at": "2026-12-12T12:00:00Z"}),
        ]
        for table, fields in protections:
            with self.subTest(table=table, fields=fields):
                self.sql("TRUNCATE topics, directus_files CASCADE;")
                self.linked_fixture()
                self.insert(table, "protection", topic_id=identifier("topic"), **fields)
                self.delete("document")
                self.assert_exists("directus_files", "document", False)
                self.assert_exists("topics", "topic")
                self.assert_exists(table, "protection")

    def test_only_unprotected_candidates_are_deleted(self):
        self.linked_fixture()
        self.insert("topics", "protected")
        self.associate("document", "protected")
        self.insert("quiz_questions", "question", topic_id=identifier("protected"))
        self.insert("topics", "manual-without-documents")
        self.insert("directus_files", "unrelated-document")
        self.insert("topics", "unrelated-topic")
        self.associate("unrelated-document", "unrelated-topic")
        self.delete("document")
        self.assert_exists("topics", "topic", False)
        for name in ("protected", "manual-without-documents", "unrelated-topic"):
            self.assert_exists("topics", name)
        self.assert_exists("quiz_questions", "question")
        self.assert_exists("file_topics", "unrelated-document/unrelated-topic")

    def test_failure_after_cleanup_rolls_back_all_deletions(self):
        self.linked_fixture()
        self.sql("""
            CREATE FUNCTION studina_test_reject_delete() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN RAISE EXCEPTION 'Intentional rollback after cleanup'; END;
            $$;
            CREATE TRIGGER zz_test_reject_delete AFTER DELETE ON directus_files
            FOR EACH ROW EXECUTE FUNCTION studina_test_reject_delete();
        """)
        result = self.sql(f"DELETE FROM directus_files WHERE id = '{identifier('document')}';", check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Intentional rollback after cleanup", result.stderr)
        self.assert_exists("directus_files", "document")
        self.assert_exists("topics", "topic")
        self.assert_exists("file_topics", "document/topic")

    def test_simultaneous_deletion_of_shared_documents_leaves_no_orphan(self):
        self.linked_fixture("document", "other-document")
        self.race(
            f"DELETE FROM directus_files WHERE id = '{identifier('document')}';",
            f"DELETE FROM directus_files WHERE id = '{identifier('other-document')}';",
        )
        self.assert_exists("topics", "topic", False)
        self.assert_exists("directus_files", "document", False)
        self.assert_exists("directus_files", "other-document", False)

    def test_new_association_committed_while_delete_waits_preserves_topic(self):
        self.linked_fixture()
        self.insert("directus_files", "other-document")
        self.race(
            "INSERT INTO file_topics (id, file_id, topic_id) VALUES "
            f"('{identifier('other-document/topic')}', '{identifier('other-document')}', "
            f"'{identifier('topic')}');",
            f"DELETE FROM directus_files WHERE id = '{identifier('document')}';",
        )
        self.assert_exists("directus_files", "document", False)
        self.assert_exists("topics", "topic")
        self.assert_exists("file_topics", "other-document/topic")


if __name__ == "__main__":
    unittest.main()
