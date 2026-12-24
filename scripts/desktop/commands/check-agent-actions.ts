import assert from 'node:assert/strict';
import { mkdir, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { setTimeout as pause } from 'node:timers/promises';
import { createAdb } from '../lib/device-adb.ts';
import { withInstallConfirmation } from '../lib/device-install.ts';
import { ensureDeviceTestApp, installGkdDebug } from '../lib/device-test-apps.ts';
import { enableDebugAccessibility, withAutomationPaused } from '../lib/device-automation.ts';
import { readPreferredDebugAccessibility, withExistingDebugConnection } from '../lib/device-debug-connection.ts';
import { DesktopClient, until } from '../lib/desktop-client.ts';
import { repositoryRoot } from '../lib/local-paths.ts';

type FixtureState = {
  scenario: string; probe: string; clickTrace: string; agentClicks: number; agentLongPresses: number;
  agentInput: string; agentScrollY: number; now: number;
};
type SmokeResult = { success: boolean; code: string; message: string; elapsedMillis: number };

export async function checkAgentActions(serial: string, output: string, mode: 'actions' | 'loop' | 'flash' = 'actions', probe = 'SINGLE') {
  const live = mode === 'flash';
  const cases = new Map([
    ['SINGLE', { clicks: 1, trace: '' }],
    ['CHOICE', { clicks: 1, trace: 'Blue' }],
    ['ORDER', { clicks: 2, trace: 'Blue Red' }],
    ['DONE', { clicks: 0, trace: 'Blue' }],
    ['MISSING', { clicks: 0, trace: '' }],
  ]);
  const expected = cases.get(probe);
  assert.ok(expected, 'Unknown fixture case');
  const key = live ? process.env.DEEPSEEK_API_KEY?.trim() : undefined;
  if (live && !key) throw new Error('DEEPSEEK_API_KEY is required');
  if (live) delete process.env.DEEPSEEK_API_KEY;
  const folder = resolve(output);
  await mkdir(folder, { recursive: true });
  const adb = withInstallConfirmation(createAdb(serial));
  const pkg = 'li.songe.gkd.debug';
  const fixture = 'li.gkd.a11y.fixture';
  const report: { serial: string; sdk: string; steps: unknown[] } = {
    serial, sdk: (await adb('shell', 'getprop', 'ro.build.version.sdk')).toString().trim(), steps: [],
  };
  const fixtureState = async (): Promise<FixtureState | null> =>
    JSON.parse((await adb('shell',
      `run-as ${fixture} sh -c 'if [ -f files/state.json ]; then cat files/state.json; else printf null; fi'`
    )).toString());
  const foreground = async () =>
    (await adb('shell', 'dumpsys', 'activity', 'activities')).toString()
      .split(/\r?\n/).find(line => line.includes('topResumedActivity')) ?? '';
  try {
    await withAutomationPaused(adb, folder, async () => {
      await installGkdDebug(adb);
      await ensureDeviceTestApp(adb, fixture, resolve(repositoryRoot, 'gkd-a11y-fixture/build/outputs/apk/debug/gkd-a11y-fixture-debug.apk'));
      await adb('shell', 'am', 'start', '-W', '-n', `${pkg}/li.gkd.app.MainActivity`);
      await pause(1000);
      await withExistingDebugConnection(adb, AbortSignal.timeout(180_000), async ({ port, token }) => {
        await enableDebugAccessibility(adb, await readPreferredDebugAccessibility(port, token));
        const client = new DesktopClient(port);
        const request = <T>(path: string, body?: unknown) =>
          client.json<T>(path, body, { headers: { Authorization: `Bearer ${token}` } });
        await until(() => request<any>('debug/readiness'), r => r.runtime.engine.attached, 'Accessibility input lane attached');
        const execute = async (step: string, expectedCode = 'SUCCESS') => {
          const result = await request<SmokeResult>(`debug/android/agent-action-smoke/${step}`, {});
          report.steps.push({ step, ...result });
          console.log(step, result.code, result.elapsedMillis);
          assert.equal(result.code, expectedCode, JSON.stringify(result));
          assert.equal(result.success, expectedCode === 'SUCCESS');
          return result;
        };
        const capture = async (step: string) => {
          const state = await fixtureState();
          assert.ok(state, 'Fixture state missing');
          report.steps.push({ evidence: step, state });
          await writeFile(resolve(folder, `${step}.png`), await adb('exec-out', 'screencap', '-p'));
        };
        // GKD's catalog debounces package changes, so wait for the freshly installed fixture.
        const checkCandidates = async () => {
          const candidates = await until(
            () => request<{ label: string; packageName: string }[]>('debug/android/agent-app-candidates'),
            list => list.some(app => app.packageName === fixture), 'Fixture listed as an app candidate');
          const packages = candidates.map(app => app.packageName);
          const launchers = new Set((await adb('shell', 'cmd', 'package', 'query-activities', '--brief',
            '-a', 'android.intent.action.MAIN', '-c', 'android.intent.category.LAUNCHER')).toString()
            .split(/\r?\n/).map(line => line.trim().split('/')[0]).filter(name => name && !name.includes(' ')));
          report.steps.push({
            step: 'candidates', count: candidates.length,
            fixture: candidates.find(app => app.packageName === fixture),
            notLauncher: packages.filter(name => !launchers.has(name)),
            launcherNotOffered: [...launchers].filter(name => !packages.includes(name)),
          });
          console.log('candidates', candidates.length);
          assert.ok(!packages.includes(pkg), 'Host app must not be a candidate');
          assert.equal(new Set(packages).size, packages.length, 'Duplicate candidate package');
        };
        // Uptime starts over after an emulator reboot, but state.json survives it.
        const previous = await fixtureState();
        // Loop tests start from a prepared fixture, independently of the Action smoke route.
        if (mode !== 'actions') {
          await adb('shell', 'am', 'start', '-W', '-n', `${fixture}/.FixtureActivity`, '--es', 'scenario', 'agent-actions', '--es', 'probe', probe);
        } else {
          await checkCandidates();
          await execute('open');
        }
        await until(foreground, line => line.includes(fixture), 'Fixture foreground');
        await until(fixtureState, state => !!state && state.scenario === 'agent-actions' &&
          state.now !== previous?.now, 'Fresh fixture activity ready');
        // The activity writes state.json before Android finishes its entrance animation.
        if (mode !== 'actions') await pause(600);
        await capture('01-open');
        if (mode !== 'actions') {
          const before = await fixtureState();
          assert.equal(before?.probe, probe, 'Unexpected fixture probe before model handoff');
          assert.equal(before.agentClicks, 0);
          if (live) assert.equal(before.clickTrace, probe === 'DONE' ? 'Blue' : '');
          const handoff = `cache/agent-flash-${probe}`;
          try {
            if (key) {
              assert.ok(adb.withInput);
              await adb.withInput(Buffer.from(key), 'shell', '-T',
                `run-as ${pkg} sh -c 'umask 077 && cat > ${handoff}'`);
            }
            const { runId } = await request<{ runId: string }>(
              'debug/android/agent/start' + (live ? `?flash=${probe}` : ''), {});
            const path = `debug/android/agent/${runId}`;
            try {
              const result = await until(
                () => request<{ stage: string; calls: string; steps: string; model: string; promptTokens: string; completionTokens: string; cachedTokens: string }>(path),
                r => !['PREPARING', 'OBSERVING', 'THINKING', 'EXECUTING', 'STOPPING'].includes(r.stage),
                'Fixture agent terminal state', live ? 150_000 : 6_000,
              );
              // Peak CNY rates per million tokens. Missing usage cannot be priced.
              const input = Number(result.promptTokens);
              const outputTokens = Number(result.completionTokens);
              const cached = Number(result.cachedTokens);
              const estimatedPeakCny = live && [input, outputTokens, cached].every(Number.isFinite)
                ? ((input - cached) * 2 + cached * 0.04 + outputTokens * 8) / 1_000_000 : null;
              report.steps.push({ probe, ...result, estimatedPeakCny });
              await capture('02-loop');
              assert.equal(result.stage, probe === 'MISSING' ? 'MODEL_FAILED' : 'MODEL_FINISHED');
              assert.equal(Number(result.steps), expected.clicks);
              if (live) {
                assert.notEqual(result.model, 'fixture-local');
                assert.ok(Number(result.calls) >= expected.clicks + 1 && Number(result.calls) <= 10);
              } else assert.equal(result.calls, '2');
              const after = await fixtureState();
              assert.equal(after?.probe, probe, 'Fixture probe changed during run');
              assert.equal(after.agentClicks, expected.clicks);
              if (live) assert.equal(after.clickTrace, expected.trace);
              assert.equal(after.agentLongPresses, 0);
              assert.equal(after.agentInput, '');
              assert.equal(after.agentScrollY, 0);
              assert.ok((await foreground()).includes(fixture));
            } finally {
              await request(`${path}/stop`, {});
            }
          } finally {
            if (live) await adb('shell', 'run-as', pkg, 'rm', '-f', handoff);
          }
          return;
        }
        const waited = await execute('wait');
        assert.ok(waited.elapsedMillis >= 550, '600 ms wait did not complete');
        await execute('click');
        await until(fixtureState, state => state?.agentClicks === 1, 'Click changes fixture state');
        await capture('02-click');
        await execute('long');
        await until(fixtureState, state => state?.agentLongPresses === 1, 'Long press changes fixture state');
        await capture('03-long');
        await execute('input');
        await until(fixtureState, state => state?.agentInput === 'Agent 蓝牙', 'Input updates the real EditText');
        await capture('04-input');
        await execute('stale', 'NODE_NOT_FOUND');
        await execute('reject', 'NODE_NOT_ACTIONABLE');
        assert.equal((await fixtureState())?.agentClicks, 1, 'Rejected actions triggered a click');
        await execute('swipe');
        await until(fixtureState, state => (state?.agentScrollY ?? 0) > 0, 'Swipe changes ScrollView position');
        await capture('05-swipe');
        await execute('back');
        await until(foreground, line => !line.includes(fixture) && line.length > 0, 'Back exits fixture');
        await writeFile(resolve(folder, '06-back.png'), await adb('exec-out', 'screencap', '-p'));
      });
    }, undefined, { accessibilityForDiagnostics: true });
    return report;
  } finally {
    await writeFile(resolve(folder, 'results.json'), JSON.stringify(report, null, 2));
  }
}
