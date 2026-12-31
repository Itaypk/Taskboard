import type { Board } from './api';

/** Which kinds of AI a board's owners let read it. */
export type BoardAiAccess = 'both' | 'builtIn' | 'assistants' | 'none';

/** `instanceAi`: whether this instance has AI of its own; without it the built-in switch means nothing. */
export function boardAiAccess(board: Pick<Board, 'aiEnabled' | 'externalAiEnabled'>, instanceAi: boolean): BoardAiAccess {
  const builtIn = instanceAi && board.aiEnabled;
  if (builtIn) return board.externalAiEnabled ? 'both' : 'builtIn';
  return board.externalAiEnabled ? 'assistants' : 'none';
}
