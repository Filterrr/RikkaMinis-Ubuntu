#!/usr/bin/env python3
"""Bounded acceptance commands; Linux tracks individual descendant identities.

No killpg: an unrelated process may share a process group. Linux descendant
signals require an identity-bound pidfd; without kernel support the command is
not launched. Other platforms explicitly report direct-child-only cleanup.
A cleanup deadline or scan error is a failed acceptance, never a clean success.
"""
from __future__ import annotations
import ctypes
import json
import math
import tempfile
import os
from pathlib import Path
import signal
import subprocess
import sys
import time

_KILL = getattr(signal, 'SIGKILL', 9)


def _require_pidfds():
    """Check before launching anything: a numeric-PID fallback has a reuse race."""
    if not hasattr(os, 'pidfd_open') or not hasattr(signal, 'pidfd_send_signal'):
        raise RuntimeError('Linux acceptance requires pidfd_open/pidfd_send_signal')
    fd = os.pidfd_open(os.getpid())
    try:
        signal.pidfd_send_signal(fd, 0)
    finally:
        os.close(fd)


def _snapshot():
    result = {}
    for path in Path('/proc').glob('[0-9]*/stat'):
        try:
            fields = path.read_text().rsplit(')', 1)[1].split()
            result[int(path.parent.name)] = (int(fields[1]), int(fields[19]), fields[0])
        except (OSError, ValueError, IndexError):
            continue
    return result


class _Tree:
    def __init__(self, proc):
        self.proc = proc
        self.linux = sys.platform.startswith('linux') and Path('/proc/self/stat').exists()
        self.known = {}
        self.fds = {}
        self.errors = []
        self.adopted = bool(getattr(proc, '_acceptance_subreaper', False))
        if self.linux:
            snap = _snapshot()
            if proc.pid in snap:
                self._remember(proc.pid, snap[proc.pid][1])
            else:
                self.linux = False

    def _remember(self, pid, start):
        # A recycled PID may itself be a new owned descendant. Drop the old
        # identity's pidfd before remembering/reopening for the new one.
        previous_fd = self.fds.pop(pid, None)
        if previous_fd is not None:
            os.close(previous_fd)
        self.known[pid] = start
        if hasattr(os, 'pidfd_open') and hasattr(signal, 'pidfd_send_signal'):
            try:
                fd = os.pidfd_open(pid)
                # Opening a pidfd races exit/reuse, so check identity after open.
                if _snapshot().get(pid, (None, None))[1] == start:
                    self.fds[pid] = fd
                else:
                    os.close(fd)
            except OSError:
                pass

    def live(self):
        if not self.linux:
            return [self.proc.pid] if self.proc.poll() is None else []
        snap = _snapshot()
        parents = {pid for pid, start in self.known.items()
                   if pid in snap and snap[pid][1] == start}
        changed = True
        while changed:
            changed = False
            for pid, (parent, start, state) in snap.items():
                if parent in parents and self.known.get(pid) != start:
                    self._remember(pid, start)
                    parents.add(pid)
                    changed = True
        return [pid for pid, start in self.known.items()
                if pid in snap and snap[pid][1] == start and snap[pid][2] not in ('Z', 'X')]

    def send(self, pid, sig):
        try:
            if not self.linux:
                if self.proc.poll() is None:
                    self.proc.terminate() if sig == signal.SIGTERM else self.proc.kill()
            elif pid in self.fds:
                signal.pidfd_send_signal(self.fds[pid], sig)
            elif pid in self.known and _snapshot().get(pid, (None, None))[1] == self.known[pid]:
                # Retry a transient open failure, but never signal a descendant
                # by numeric PID: check-then-kill cannot be atomic.
                self._remember(pid, self.known[pid])
                if pid in self.fds:
                    signal.pidfd_send_signal(self.fds[pid], sig)
                else:
                    error = {'pid': pid, 'operation': 'signal', 'error': 'PidfdUnavailable'}
                    if error not in self.errors:
                        self.errors.append(error)
        except ProcessLookupError:
            pass
        except OSError as exc:
            error = {'pid': pid, 'operation': 'signal', 'error': type(exc).__name__}
            if error not in self.errors:
                self.errors.append(error)

    def close(self):
        fds, self.fds = self.fds, {}
        for pid, fd in fds.items():
            try:
                os.close(fd)
            except OSError as exc:
                self.errors.append({'pid': pid, 'operation': 'close', 'error': type(exc).__name__})


def _cleanup_command(proc, tree, *, terminate_grace, cleanup_timeout, poll_interval):
    """Best-effort bounded cleanup. An uncertain scan/deadline is never success."""
    def error(operation, exc):
        record = {'operation': operation, 'error': type(exc).__name__}
        if record not in tree.errors:
            tree.errors.append(record)

    def sample():
        try:
            return tree.live()
        except Exception as exc:
            error('scan', exc)
            # Known pidfds remain safe even if /proc has a transient read error.
            # Keep trying subsequent scans rather than aborting finally cleanup.
            return list(tree.known) if tree.linux else ([proc.pid] if proc.poll() is None else [])

    def send(pid, sig):
        try:
            tree.send(pid, sig)
        except Exception as exc:
            error('signal', exc)

    deadline_exceeded = False
    try:
        # Give native acceptance finally blocks a chance to close their windows.
        if proc.poll() is None:
            send(proc.pid, signal.SIGTERM)
            end = time.monotonic() + terminate_grace
            while time.monotonic() < end:
                sample()
                if proc.poll() is not None:
                    break
                time.sleep(poll_interval)
        end = time.monotonic() + cleanup_timeout
        kill_at = time.monotonic() + cleanup_timeout / 2
        while True:
            live = sample()
            if not live:
                break
            sig = _KILL if time.monotonic() >= kill_at else signal.SIGTERM
            for pid in live:
                if tree.adopted and pid == proc.pid:
                    continue  # reaper must stay alive to adopt the next generation
                send(pid, sig)
            if tree.adopted:
                send(proc.pid, signal.SIGTERM)
            proc.poll()
            if time.monotonic() >= end:
                # A final fork may be invisible after the reaper is killed. Mark
                # uncertainty BEFORE ending it; an empty later scan cannot pass.
                deadline_exceeded = True
                tree.errors.append({'operation': 'cleanup', 'error': 'CleanupDeadlineExceeded'})
                for pid in sample():  # discover recently adopted children while S exists
                    if not (tree.adopted and pid == proc.pid):
                        send(pid, _KILL)
                break
            time.sleep(poll_interval)
    except Exception as exc:
        error('cleanup', exc)
    finally:
        # Scan exceptions above do not bypass emergency signals or child wait.
        live = sample()
        for pid in live:
            if not (tree.adopted and pid == proc.pid):
                send(pid, _KILL)
        if proc.poll() is None:
            if tree.adopted:
                # Only needed on an incomplete drain; successful reapers exit
                # themselves after waitpid confirms no owned children remain.
                record = {'operation': 'cleanup', 'error': 'ReaperForcedExit'}
                if record not in tree.errors:
                    tree.errors.append(record)
            send(proc.pid, _KILL)
        try:
            proc.wait(timeout=max(.2, poll_interval * 2))
        except subprocess.TimeoutExpired as exc:
            error('wait', exc)
        remaining = sorted(sample())
    return {'remainingPIDs': remaining, 'cleanupDeadlineExceeded': deadline_exceeded,
            'cleanupComplete': not remaining and not tree.errors}


def run_command(command, *, cwd=None, env=None, stdout=None, timeout=300,
                terminate_grace=2.0, cleanup_timeout=3.0, poll_interval=.02):
    """Return JSON-safe status, never discard logs; clean descendants on every exit.

    stdout must be a file (not PIPE): inherited writers must not block completion.
    The direct child gets SIGTERM first, leaving its finally blocks a grace period.
    Linux uses a dedicated subreaper, so even children that fork/reparent between
    scans remain owned descendants. Other platforms report direct-child-only.
    """
    for value in (timeout, terminate_grace, cleanup_timeout, poll_interval):
        if not math.isfinite(value) or value <= 0:
            raise ValueError('timeouts and polling interval must be finite and positive')
    if stdout == subprocess.PIPE:
        raise ValueError('Use a file for stdout, not PIPE')
    started = time.monotonic()
    result = {'exitCode': 125, 'timedOut': False, 'remainingPIDs': [],
              'cleanupErrors': [], 'cleanupComplete': True,
              'cleanupDeadlineExceeded': False, 'tracking': 'not-started'}
    proc = tree = None
    status_dir = tempfile.TemporaryDirectory(prefix='acceptance-process-')
    status = Path(status_dir.name) / 'status.json'
    linux = sys.platform.startswith('linux') and Path('/proc/self/stat').exists()
    interrupted = None
    try:
        if linux:
            _require_pidfds()
        launch = [sys.executable, str(Path(__file__).resolve()), '--supervise', str(status), *command] if linux else command
        proc = subprocess.Popen(launch, cwd=cwd, env=env, stdout=stdout,
                                stderr=subprocess.STDOUT)
        proc._acceptance_subreaper = linux
        tree = _Tree(proc)
        result['tracking'] = 'linux-subreaper-proc' if linux else 'direct-child-only'
        deadline = started + timeout
        while True:
            tree.live()  # sample before poll/reap, preserving parent identity
            if linux and status.exists():
                result.update(json.loads(status.read_text()))
                break
            code = proc.poll()
            if code is not None:
                result['exitCode'] = 125 if linux else code
                if linux and status.exists():
                    result.update(json.loads(status.read_text()))
                elif linux:
                    result['error'] = {'type': 'SupervisorExit', 'message': 'Supervisor exited without command status'}
                break
            if time.monotonic() >= deadline:
                result.update(exitCode=124, timedOut=True)
                break
            time.sleep(min(poll_interval, max(.001, deadline - time.monotonic())))
    except Exception as exc:
        result['error'] = {'type': type(exc).__name__, 'message': str(exc)}
    except BaseException as exc:
        interrupted = exc
    finally:
        if proc is not None:
            if tree is None:
                tree = _Tree(proc)
            try:
                result.update(_cleanup_command(proc, tree, terminate_grace=terminate_grace,
                    cleanup_timeout=cleanup_timeout, poll_interval=poll_interval))
            except Exception as exc:
                tree.errors.append({'operation': 'cleanup', 'error': type(exc).__name__})
                result['cleanupComplete'] = False
            finally:
                tree.close()
                result['cleanupErrors'] = tree.errors
                result['cleanupComplete'] = result['cleanupComplete'] and not tree.errors
                if not result['cleanupComplete'] and result['exitCode'] == 0:
                    result['exitCode'] = 125
        result['elapsedSeconds'] = round(time.monotonic() - started, 3)
    status_dir.cleanup()
    if interrupted is not None:
        raise interrupted
    return result


def _supervise(status, command):
    # This separate process adopts ONLY this command's orphans; never change the
    # caller's process-wide subreaper state or reap its unrelated subprocesses.
    libc = ctypes.CDLL(None, use_errno=True)
    if libc.prctl(36, 1, 0, 0, 0) != 0:  # PR_SET_CHILD_SUBREAPER
        raise OSError(ctypes.get_errno(), 'PR_SET_CHILD_SUBREAPER failed')
    child = None
    stopping = False

    def stop(signum, frame):
        nonlocal stopping
        if not stopping:
            stopping = True
            if child is not None and child.poll() is None:
                child.terminate()

    signal.signal(signal.SIGTERM, stop)
    try:
        child = subprocess.Popen(command)
        if stopping:
            child.terminate()
        code = child.wait()
        record = {'exitCode': code}
    except Exception as exc:
        record = {'exitCode': 125, 'error': {'type': type(exc).__name__, 'message': str(exc)}}
    target = Path(status)
    temporary = target.with_suffix('.tmp')
    temporary.write_text(json.dumps(record))
    temporary.replace(target)
    while True:
        try:
            pid, _ = os.waitpid(-1, os.WNOHANG)
        except ChildProcessError:
            return
        if not pid:
            time.sleep(.01)


if __name__ == '__main__':
    if len(sys.argv) >= 4 and sys.argv[1] == '--supervise':
        _supervise(sys.argv[2], sys.argv[3:])
    else:
        raise SystemExit('Internal acceptance process supervisor')
