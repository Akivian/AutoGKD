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
  scenario: string; agentClicks: number; agentLongPresses: number;
  agentInput: string; agentScrollY: number; now: number;
};
type SmokeResult = { success: boolean; code: string; message: string; elapsedMillis: number };

export async function checkAgentActions(serial: string, output: string, mode: 'actions' | 'loop' = 'actions') {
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
        const previous = await fixtureState();
        // Loop tests start from a prepared fixture, independently of the Action smoke route.
        if (mode === 'loop') {
          await adb('shell', 'am', 'start', '-W', '-n', `${fixture}/.FixtureActivity`, '--es', 'scenario', 'agent-actions');
        } else {
          await execute('open');
        }
        await until(foreground, line => line.includes(fixture), 'Fixture foreground');
        await until(fixtureState, state => !!state && state.scenario === 'agent-actions' &&
          state.now > (previous?.now ?? 0), 'Fresh fixture activity ready');
        // The activity writes state.json before Android finishes its entrance animation.
        if (mode === 'loop') await pause(600);
        await capture('01-open');
        if (mode === 'loop') {
          const before = await fixtureState();
          assert.equal(before?.agentClicks, 0);
          const { runId } = await request<{ runId: string }>('debug/android/agent/start', {});
          const path = `debug/android/agent/${runId}`;
          try {
            const result = await until(
              () => request<{ stage: string; calls: string; steps: string }>(path),
              r => !['PREPARING', 'OBSERVING', 'THINKING', 'EXECUTING', 'STOPPING'].includes(r.stage),
              'Fixture agent terminal state',
            );
            report.steps.push(result);
            await capture('02-loop');
            assert.equal(result.stage, 'MODEL_FINISHED');
            assert.equal(result.steps, '1');
            assert.equal(result.calls, '2');
            const after = await fixtureState();
            assert.equal(after?.agentClicks, 1);
            assert.equal(after.agentLongPresses, 0);
            assert.equal(after.agentInput, '');
            assert.equal(after.agentScrollY, 0);
            assert.ok((await foreground()).includes(fixture));
          } finally {
            await request(`${path}/stop`, {});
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
