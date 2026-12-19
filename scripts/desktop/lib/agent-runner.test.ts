import assert from 'node:assert/strict';
import test from 'node:test';
import { runAgent, type AgentAction, type AgentObservation } from './agent-runner.ts';

const initial: AgentObservation = { status: 'ready', observationId: 'first', tree: '[1] EditText set_text' };

test('a fresh observation binds each action and default traces omit screen and input contents', async () => {
  const sent: AgentAction[] = [];
  const result = await runAgent({
    signal: new AbortController().signal,
    observe: async () => initial,
    decide: async (_observation, previous) => previous ? {} : { action: { type: 'set_text', node: 1, text: 'draft' } },
    act: async action => {
      sent.push(action);
      return { status: 'executed', observation: { ...initial, observationId: 'second', tree: 'draft' } };
    },
  });
  assert.deepEqual(sent, [{ type: 'set_text', node: 1, text: 'draft', observationId: 'first' }]);
  assert.equal(result.status, 'decision_finished');
  assert.doesNotMatch(JSON.stringify(result), /draft|EditText|first|second/);
});

test('equivalent observations stop a repeating action after three attempts', async () => {
  let count = 0;
  const result = await runAgent({
    signal: new AbortController().signal,
    observe: async () => initial,
    decide: async () => ({ action: { type: 'click', node: 1 } }),
    act: async () => ({ status: 'executed', observation: { ...initial, observationId: String(++count) } }),
  });
  assert.equal(result.status, 'no_progress');
  assert.equal(count, 3);
});

test('an interrupted decision cannot dispatch a late model action', async () => {
  const controller = new AbortController();
  const result = runAgent({
    signal: controller.signal,
    observe: async () => initial,
    decide: async () => {
      controller.abort(new Error('stopped'));
      return { action: { type: 'click', node: 1 } };
    },
    act: async () => assert.fail('late action was dispatched'),
  });
  assert.equal((await result).status, 'interrupted');
  assert.equal((await result).reason, 'stopped');
});

test('leaving the approved app scope ends the run without another model request', async () => {
  let decisions = 0;
  const result = await runAgent({
    signal: new AbortController().signal,
    observe: async () => initial,
    decide: async () => {
      decisions++;
      return { action: { type: 'back' } };
    },
    act: async () => ({ status: 'executed', observation: { status: 'out_of_scope' } }),
  });
  assert.equal(result.status, 'out_of_scope');
  assert.equal(decisions, 1);
});
