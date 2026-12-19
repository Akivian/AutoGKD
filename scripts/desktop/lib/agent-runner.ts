export interface AgentObservation {
  status: string;
  observationId?: string;
  packageName?: string;
  windowId?: number;
  bounds?: { left: number; top: number; right: number; bottom: number };
  tree?: string;
  truncated?: boolean;
}

export const actionTypes = [
  'click', 'long_press', 'set_text', 'scroll_forward', 'scroll_backward',
  'tap', 'swipe', 'launch', 'back', 'home', 'wait',
] as const;

export interface AgentAction {
  type: typeof actionTypes[number];
  observationId?: string;
  node?: number;
  text?: string;
  app?: string;
  x?: number;
  y?: number;
  endX?: number;
  endY?: number;
  millis?: number;
}

export interface AgentActionResult {
  status: string;
  observation: AgentObservation;
  candidates?: string[];
}

export interface AgentDecision {
  action?: AgentAction;
  usage?: { input: number; output: number };
}

export interface AgentStep {
  step: number;
  action: AgentAction['type'];
  node?: number;
  status: string;
  observationChars: number;
  decisionMs: number;
  actionMs: number;
  usage?: AgentDecision['usage'];
  observation?: AgentObservation;
  actionInput?: AgentAction;
}

export interface AgentRunResult {
  status: string;
  steps: AgentStep[];
  initial?: AgentObservation;
  reason?: string;
}

export function parseAgentAction(input: unknown): AgentAction {
  if (typeof input !== 'object' || input === null || Array.isArray(input)) throw new Error('Invalid agent action');
  const action = input as Record<string, unknown>;
  const allowed = ['type', 'observationId', 'node', 'text', 'app', 'x', 'y', 'endX', 'endY', 'millis'];
  if (!actionTypes.includes(action.type as AgentAction['type']) ||
      Object.keys(action).some(key => !allowed.includes(key))) throw new Error('Invalid agent action');
  for (const key of ['observationId', 'text', 'app']) {
    if (action[key] !== undefined && typeof action[key] !== 'string') throw new Error('Invalid agent action text field');
  }
  for (const key of ['node', 'x', 'y', 'endX', 'endY', 'millis']) {
    if (action[key] !== undefined && !Number.isSafeInteger(action[key])) throw new Error('Invalid agent action number field');
  }
  return action as unknown as AgentAction;
}

export async function runAgent(options: {
  observe: () => Promise<AgentObservation>;
  act: (action: AgentAction) => Promise<AgentActionResult>;
  decide: (observation: AgentObservation, lastResult?: Omit<AgentActionResult, 'observation'>,
    previous?: AgentObservation[]) => Promise<AgentDecision>;
  signal: AbortSignal;
  recordObservations?: boolean;
  report?: (step: AgentStep) => void;
}): Promise<AgentRunResult> {
  const steps: AgentStep[] = [];
  let initial: AgentObservation | undefined;
  const finish = (status: string, reason?: string) => ({ status, steps, initial, reason });
  try {
    return await run();
  } catch (error) {
    const cause: unknown = options.signal.aborted ? options.signal.reason : error;
    return finish(options.signal.aborted ? 'interrupted' : 'error',
      cause instanceof Error ? cause.message : 'Agent run ended unexpectedly');
  }

  async function run() {
    let observation = await options.observe();
    let lastResult: Omit<AgentActionResult, 'observation'> | undefined;
    if (options.recordObservations) initial = observation;
    const previous: AgentObservation[] = [];
    let lastSignature: string | undefined;
    let repeats = 0;

    for (let step = 1; step <= 20; step++) {
      options.signal.throwIfAborted();
      if (observation.status === 'out_of_scope' || observation.status === 'device_locked') {
        return finish(observation.status);
      }
      const started = performance.now();
      const decision = await options.decide(observation, lastResult, previous);
      options.signal.throwIfAborted();
      if (!decision.action) return finish('decision_finished');
      const action = { ...decision.action, observationId: observation.observationId };
      if (observation.status !== 'ready' && action.type !== 'launch' && action.type !== 'wait') {
        return finish(observation.status);
      }
      const dispatching = performance.now();
      const result = await options.act(action);
      options.signal.throwIfAborted();

      const event: AgentStep = {
        step, action: action.type, node: action.node, status: result.status,
        observationChars: observation.tree?.length ?? 0,
        decisionMs: Math.round(dispatching - started),
        actionMs: Math.round(performance.now() - dispatching),
        usage: decision.usage,
        ...(options.recordObservations ? { observation: result.observation, actionInput: action } : {}),
      };
      steps.push(event);
      options.report?.(event);

      const updated = result.observation;
      const equivalent = (a: AgentObservation, b: AgentObservation) =>
        a.status === b.status && a.packageName === b.packageName && a.windowId === b.windowId && a.tree === b.tree;
      const signature = equivalent(observation, updated) ? JSON.stringify([
        action.type, action.node, action.text, action.app, action.x, action.y, action.endX, action.endY, action.millis,
        result.status,
      ]) : undefined;
      repeats = signature === undefined ? 0 : signature === lastSignature ? repeats + 1 : 1;
      lastSignature = signature;
      if (repeats >= 3) return finish('no_progress');
      if (updated.status === 'out_of_scope' || updated.status === 'device_locked') return finish(updated.status);
      lastResult = { status: result.status, candidates: result.candidates };
      rememberObservation(previous, observation);
      observation = updated;
    }
    return finish('step_limit');
  }
}

export function rememberObservation(previous: AgentObservation[], observation: AgentObservation) {
  if (observation.status !== 'ready' || previous.at(-1)?.observationId === observation.observationId) return;
  previous.push({ ...observation, tree: observation.tree?.slice(0, 2_000) });
  if (previous.length > 2) previous.shift();
}
