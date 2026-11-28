"""Append this entry point to load.py with its __main__ block removed."""
EMAIL = "m6-03-long@example.invalid"
login_times = []


def login_for_load(client, password):
    now = time.monotonic()
    login_times[:] = [previous for previous in login_times if now - previous < 61]
    if len(login_times) == 7:
        wait = max(0, 61 - (now - login_times[0]))
        emit("auth_pace", ts=time.time(), wait_seconds=wait)
        time.sleep(wait)
        login_times.pop(0)
    login_times.append(time.monotonic())
    client.login(password)


def manual_backup(cancelled):
    # Session preparation includes a one-minute pause before the timed workload starts.
    if cancelled.wait(960):
        return
    argv = ["systemctl", "start", "promptlab-backup.service"]
    emit("backup_command_start", ts=time.time(), argv=argv)
    group = Path("/sys/fs/cgroup/system.slice/promptlab-backup.service")
    with subprocess.Popen(argv, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as process:
        deadline = time.monotonic() + 240
        while process.poll() is None and time.monotonic() < deadline:
            try:
                memory = int((group / "memory.current").read_text())
                cpu = read_fields(group / "cpu.stat", {"usage_usec"})
                events = read_fields(group / "memory.events", {"oom", "oom_kill"})
                sample("backup-overlap")
                emit("backup_cgroup", ts=time.time(), memory_bytes=memory, cpu=cpu, memory_events=events)
            except FileNotFoundError:
                # The oneshot unit cgroup exists only while the service is running.
                pass
            time.sleep(0.5)
        if process.poll() is None:
            process.kill()
            process.communicate()
            emit("backup_command_end", ts=time.time(), rc=None, code="COMMAND_TIMEOUT")
            return
        stdout, stderr = process.communicate()
        emit("backup_command_end", ts=time.time(), rc=process.returncode, stdout=stdout, stderr=stderr)


def run_long():
    started = time.time()
    emit("run_start", ts=started, target=HOST, backup_trigger="owner-authorized-manual")
    command(["systemctl", "list-timers", "promptlab-backup.timer", "--no-pager"])
    command(["systemctl", "show", "promptlab", "-p", "MainPID", "-p", "NRestarts", "-p", "Result"])
    command(["sha256sum", "/opt/promptlab/prompt-practice.jar"])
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
    login_for_load(smoke, password)
    problem = smoke.call("GET", "/api/problems/002", 200)
    if problem["version"] != INTENT["version"]:
        raise ProbeError("PROBLEM_VERSION_CHANGED")
    step, status, code, _ = smoke.transaction()
    emit("preflight", step=step, status=status, code=code)
    if step != "ok":
        return 3
    smoke.call("POST", "/api/auth/logout", 204)
    smoke.connection.close()

    stage("gradient-10", 10, 300, password)
    check_logs(started)

    cancelled = threading.Event()
    backup = threading.Thread(target=manual_backup, args=(cancelled,))
    backup.start()
    try:
        stage("long-10", 10, 1800, password)
    finally:
        cancelled.set()
        backup.join()
    check_logs(started)
    command(["systemctl", "list-timers", "promptlab-backup.timer", "--no-pager"])
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(run_long())
    except ProbeError as error:
        emit("fatal", code=error.code, status=error.http)
        raise SystemExit(5)
