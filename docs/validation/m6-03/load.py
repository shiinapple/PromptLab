"""Run on the target via SSH stdin. Stdout is JSON Lines evidence."""
import concurrent.futures
import datetime
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import socket
import ssl
import subprocess
import sys
import threading
import time
import uuid
from http.cookies import SimpleCookie

HOST = "lab.shiinapple.cn"
DB = Path("/opt/promptlab/data/prompt-practice.sqlite3")
BACKUPS = Path("/opt/promptlab/backups")
EMAIL = "m6-03-load@example.invalid"
PERIOD = 0.250
TLS = ssl.create_default_context()
LOCK = threading.Lock()
INTENT = {"problemId": "002", "version": 2, "caseId": "case-1", "mode": "DIRECT",
          "slots": {"user": "{{requirement}}\\n只输出符合题面约束的 JSON。"}}
RAW = json.dumps({"cases": [
    {"length": n, "expectedValid": valid}
    for n, valid in [(13, False), (12, True), (11, True), (7, True), (6, True), (5, False)]
]}, separators=(",", ":"))


def emit(kind, **values):
    with LOCK:
        print(json.dumps({"event": kind, **values}, separators=(",", ":")), flush=True)


def command(argv, match=None):
    result = subprocess.run(argv, text=True, capture_output=True, timeout=25)
    output = result.stdout if match is None else "\n".join(
        line for line in result.stdout.splitlines() if match.search(line)
    )
    emit("command", argv=argv, rc=result.returncode, stdout=output, stderr=result.stderr)
    return result


class LoopbackHTTPS(http.client.HTTPSConnection):
    def connect(self):
        raw_socket = socket.create_connection(("127.0.0.1", 443), self.timeout)
        self.sock = self._context.wrap_socket(raw_socket, server_hostname=HOST)


class ProbeError(Exception):
    def __init__(self, code, http=0):
        self.code = code
        self.http = http


class Client:
    def __init__(self):
        self.connection = LoopbackHTTPS(HOST, timeout=6, context=TLS)
        self.cookies = SimpleCookie()
        self.csrf = {}

    def call(self, method, path, expected, payload=None, extra=None):
        headers = {"Origin": "https://" + HOST, "User-Agent": "PromptLab-M6-03",
                   **self.csrf, **(extra or {})}
        if self.cookies:
            headers["Cookie"] = "; ".join(item.OutputString().split(";", 1)[0]
                                          for item in self.cookies.values())
        body = None
        if payload is not None:
            headers["Content-Type"] = "application/json"
            body = json.dumps(payload, ensure_ascii=False).encode()
        self.connection.request(method, path, body=body, headers=headers)
        response = self.connection.getresponse()
        data = response.read()
        for name, value in response.getheaders():
            if name.lower() == "set-cookie":
                self.cookies.load(value)
        try:
            parsed = json.loads(data) if data else {}
        except ValueError:
            parsed = {}
        if response.status != expected:
            code = parsed.get("code", "UNEXPECTED_STATUS") if isinstance(parsed, dict) else "UNEXPECTED_STATUS"
            if not isinstance(code, str) or not re.fullmatch("[A-Z0-9_]{1,80}", code):
                code = "UNEXPECTED_STATUS"
            raise ProbeError(code, response.status)
        return parsed

    def token(self):
        token = self.call("GET", "/api/auth/csrf", 200)
        self.csrf = {token["headerName"]: token["token"]}

    def login(self, password):
        self.token()
        self.call("POST", "/api/auth/login", 204, {"email": EMAIL, "password": password})
        self.token()

    def transaction(self):
        step = "create"
        start = time.perf_counter()
        times = []
        try:
            created = self.call("POST", "/api/runs", 201, INTENT,
                                {"Idempotency-Key": "m6-03-" + uuid.uuid4().hex})
            times.append(time.perf_counter() - start)
            if created.get("status") != "PENDING":
                raise ProbeError("CREATE_MISMATCH")
            run_id = str(uuid.UUID(created["runId"]))
            step = "submit"
            mark = time.perf_counter()
            result = self.call("POST", "/api/runs/" + run_id + "/result", 200,
                               {"status": "COMPLETED", "rawOutput": RAW,
                                "reported": {"modelId": "mock-m6-03"}})
            times.append(time.perf_counter() - mark)
            if result.get("status") != "COMPLETED" or result.get("verdict") != "PASSED":
                raise ProbeError("VERDICT_MISMATCH")
            step = "read"
            mark = time.perf_counter()
            stored = self.call("GET", "/api/runs/" + run_id, 200)
            times.append(time.perf_counter() - mark)
            if (stored.get("runId"), stored.get("status"), stored.get("verdict"), stored.get("rawOutput")) != (
                run_id, "COMPLETED", "PASSED", RAW
            ):
                raise ProbeError("READBACK_MISMATCH")
        except (OSError, http.client.HTTPException, ProbeError, KeyError, ValueError) as error:
            self.connection.close()
            return step, getattr(error, "http", 0), getattr(error, "code", type(error).__name__), times
        return "ok", 200, "", times


def read_fields(path, names):
    lines = path.read_text().splitlines()
    values = {}
    for line in lines:
        key, *rest = line.split()
        key = key.rstrip(":")
        if key in names:
            values[key] = int(rest[0])
    return values


def file_size(path):
    try:
        return path.stat().st_size
    except FileNotFoundError:
        return 0


def sample(phase):
    cg = Path("/sys/fs/cgroup/system.slice/promptlab.service")
    pid = int((cg / "cgroup.procs").read_text().split()[0])
    process = read_fields(Path(f"/proc/{pid}/status"), {"VmRSS", "VmHWM"})
    memory = read_fields(Path("/proc/meminfo"), {"MemAvailable", "MemTotal", "SwapTotal"})
    events = read_fields(cg / "memory.events", {"oom", "oom_kill", "high", "max"})
    cpu = read_fields(cg / "cpu.stat", {"usage_usec"})
    stat = os.statvfs(DB.parent)
    cpu_ticks = list(map(int, Path("/proc/stat").read_text().splitlines()[0].split()[1:9]))
    count = sum(1 for f in BACKUPS.iterdir() if f.name.endswith(".sqlite3"))
    emit("resource", phase=phase, ts=time.time(), pid=pid, host_cpu_ticks=cpu_ticks,
         process=process, host_memory=memory, cgroup_cpu=cpu, cgroup_memory_events=events,
         cgroup_memory_bytes=int((cg / "memory.current").read_text()),
         df_available_bytes=stat.f_bavail * stat.f_frsize, df_total_bytes=stat.f_blocks * stat.f_frsize,
         db_bytes=file_size(DB), wal_bytes=file_size(Path(str(DB) + "-wal")),
         shm_bytes=file_size(Path(str(DB) + "-shm")), backup_count=count)


def stage(name, count, seconds, password):
    clients = [Client() for _ in range(count)]
    for client in clients:
        client.login(password)
    barrier = threading.Barrier(count + 1)
    stop_sampling = threading.Event()
    begin_mono = time.monotonic() + 0.2
    end_mono = begin_mono + seconds

    def worker(index, client):
        barrier.wait()
        time.sleep(max(0, begin_mono - time.monotonic()))
        while time.monotonic() < end_mono:
            begin = time.monotonic()
            ts = time.time()
            step, status, code, times = client.transaction()
            emit("transaction", phase=name, client=index, ts=round(ts, 6),
                 elapsed_ms=round((time.monotonic() - begin) * 1000, 3),
                 step=step, status=status, code=code,
                 http_ms=[round(duration * 1000, 3) for duration in times])
            time.sleep(max(0, begin + PERIOD - time.monotonic()))

    def sampler():
        while not stop_sampling.wait(5):
            try:
                sample(name)
            except (OSError, ValueError, IndexError) as error:
                emit("sample_error", phase=name, code=type(error).__name__)

    sample(name)
    emit("phase_start", phase=name, ts=time.time() + begin_mono - time.monotonic(),
         clients=count, seconds=seconds, minimum_cycle_seconds=PERIOD)
    observer = threading.Thread(target=sampler)
    observer.start()
    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=count) as executor:
            futures = [executor.submit(worker, index, client) for index, client in enumerate(clients, 1)]
            barrier.wait()
            for future in futures:
                future.result()
    finally:
        stop_sampling.set()
        observer.join()
    emit("phase_end", phase=name, ts=time.time(), actual_seconds=time.monotonic() - begin_mono)
    sample(name)
    for client in clients:
        try:
            client.call("POST", "/api/auth/logout", 204)
        except (OSError, http.client.HTTPException, ProbeError) as error:
            emit("logout_error", phase=name, code=getattr(error, "code", type(error).__name__))
        finally:
            client.connection.close()


def check_logs(start):
    since = "@" + str(int(start))
    oom = re.compile(r"\boom\b|oom-kill|out of memory|killed process|oom_reaper", re.I)
    lock = re.compile(r"SQLITE_BUSY|SQLITE_LOCKED|database (is |table is )?locked|TEMPORARILY_UNAVAILABLE", re.I)
    command(["dmesg", "--color=never"], oom)
    command(["journalctl", "-k", "--since", since, "--no-pager", "-o", "short-iso"], oom)
    command(["journalctl", "-u", "promptlab", "--since", since, "--no-pager", "-o", "short-iso"], lock)
    command(["journalctl", "-u", "promptlab-backup.service", "--since", since, "--no-pager", "-o", "short-iso"])
    command(["systemctl", "show", "promptlab", "-p", "MainPID", "-p", "NRestarts", "-p", "Result"])
    command(["systemctl", "show", "promptlab-backup.timer", "-p", "LastTriggerUSec", "-p", "NextElapseUSecRealtime"])
    command(["systemctl", "show", "promptlab-backup.service", "-p", "Result", "-p", "ExecMainCode", "-p", "ExecMainStatus"])
    command(["df", "-hT", str(DB.parent)])
    command(["df", "-i", str(DB.parent)])


def main():
    epoch = int(sys.argv[1])
    started = time.time()
    emit("run_start", ts=started, backup_epoch=epoch, target=HOST)
    command(["nproc"])
    command(["free", "-b"])
    command(["/usr/bin/java", "-version"])
    command(["sha256sum", "/opt/promptlab/prompt-practice.jar"])
    command(["systemctl", "list-timers", "promptlab-backup.timer", "--no-pager"])
    password = secrets.token_urlsafe(32)
    create = ["runuser", "-u", "promptlab", "--", "env",
              "PROMPT_PRACTICE_DB_PATH=" + str(DB),
              "/usr/bin/java", "-jar", "/opt/promptlab/prompt-practice.jar", "--ops", "create-user", EMAIL]
    result = subprocess.run(create, input=password + "\n", text=True, capture_output=True,
                            cwd="/opt/promptlab", timeout=45)
    emit("command", argv=create, rc=result.returncode,
         stdout=result.stdout if result.returncode else "dedicated account created",
         stderr=result.stderr if result.returncode else "")
    if result.returncode:
        return 2
    smoke = Client()
    smoke.login(password)
    problem = smoke.call("GET", "/api/problems/002", 200)
    if problem["version"] != INTENT["version"]:
        raise ProbeError("PROBLEM_VERSION_CHANGED")
    step, status, code, _ = smoke.transaction()
    emit("preflight", step=step, status=status, code=code)
    if step != "ok":
        return 3
    smoke.call("POST", "/api/auth/logout", 204)
    smoke.connection.close()
    for count in (1, 5, 10):
        stage(f"gradient-{count}", count, 300, password)
    check_logs(started)
    long_start = epoch - 900
    if time.time() > long_start:
        emit("backup_window_missed", ts=time.time(), planned_start=long_start)
        return 4
    emit("awaiting_daily_backup", ts=time.time(), long_start=long_start, backup_epoch=epoch)
    while time.time() < long_start:
        time.sleep(min(long_start - time.time(), 30))
    long_started = time.time()
    stage("long-10", 10, 1800, password)
    check_logs(long_started - 60)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except ProbeError as error:
        emit("fatal", code=error.code, status=error.http)
        raise SystemExit(5)
