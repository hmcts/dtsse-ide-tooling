/** Runs `fn` on the first call and ignores every later one. */
export function once<Args extends unknown[]>(fn: (...args: Args) => void): (...args: Args) => void {
  let done = false;
  return (...args) => {
    if (done) return;
    done = true;
    fn(...args);
  };
}
