// Single bounded FIFO queue: every `query` and `apply` request waits behind
// all earlier requests, guaranteeing strict read-your-writes across
// pipelined socket commands and console replays.

/** How many tasks may wait behind the currently running task. */
export const MAX_WAITING = 100;

/**
 * Runs `task` once all previously queued tasks have settled; when
 * `MAX_WAITING` tasks already wait, resolves to `overflow()` without
 * running `task`.
 */
export type Enqueue = <T>(
  task: () => Promise<T>,
  overflow: () => T,
) => Promise<T>;

export const createQueue = (maxWaiting: number = MAX_WAITING): Enqueue => {
  let tail: Promise<void> = Promise.resolve();
  let unsettled = 0;

  return <T>(task: () => Promise<T>, overflow: () => T): Promise<T> => {
    if (unsettled - 1 >= maxWaiting) {
      return Promise.resolve(overflow());
    }
    unsettled += 1;
    const result = tail.then(task);
    tail = result.then(
      () => undefined,
      () => undefined,
    );
    void tail.then(() => {
      unsettled = Math.max(0, unsettled - 1);
    });
    return result;
  };
};
