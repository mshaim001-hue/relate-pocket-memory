/// <reference types="node" />

/** A stand-in for the Android app: connects to `/phone` and speaks the frame protocol. */
export type Frame = { type: string; [key: string]: unknown };

export class MockPhone {
  readonly frames: Frame[] = [];
  private readonly waiters: { match: (frame: Frame) => boolean; resolve: (frame: Frame) => void }[] = [];
  private closed = false;

  private constructor(
    private readonly socket: WebSocket,
    private readonly answer: (body: string) => string,
  ) {
    socket.addEventListener("message", (event: MessageEvent) => this.onMessage(String(event.data)));
    socket.addEventListener("close", () => (this.closed = true));
  }

  /** `answer` turns a forwarded JSON-RPC body into the reply body. */
  static async connect(
    base: string,
    token: string,
    answer: (body: string) => string = () => "",
  ): Promise<MockPhone> {
    const url = base.replace(/^http/, "ws") + "/phone";
    // Node's WebSocket (undici) accepts request headers in its second argument.
    const socket = new (WebSocket as unknown as new (
      url: string,
      options: { headers: Record<string, string> },
    ) => WebSocket)(url, { headers: { Authorization: `Bearer ${token}` } });
    await new Promise<void>((resolve, reject) => {
      socket.addEventListener("open", () => resolve(), { once: true });
      socket.addEventListener("error", () => reject(new Error("phone socket failed to open")), { once: true });
    });
    const phone = new MockPhone(socket, answer);
    await phone.next((f) => f.type === "welcome");
    phone.send({ type: "hello" });
    return phone;
  }

  send(frame: Frame): void {
    this.socket.send(JSON.stringify(frame));
  }

  /** The next frame (already received or still to come) that matches. Frames are consumed. */
  next(match: (frame: Frame) => boolean, timeoutMs = 8000): Promise<Frame> {
    const index = this.frames.findIndex(match);
    if (index >= 0) return Promise.resolve(this.frames.splice(index, 1)[0]!);
    return new Promise((resolve, reject) => {
      const waiter = { match, resolve };
      this.waiters.push(waiter);
      setTimeout(() => {
        const at = this.waiters.indexOf(waiter);
        if (at < 0) return;
        this.waiters.splice(at, 1);
        reject(new Error(`no matching frame in ${timeoutMs} ms; got ${JSON.stringify(this.frames)}`));
      }, timeoutMs);
    });
  }

  close(): void {
    if (!this.closed) this.socket.close();
  }

  private onMessage(text: string): void {
    const frame = JSON.parse(text) as Frame;
    if (frame.type === "rpc") {
      this.send({ type: "rpc_result", id: String(frame.id), body: this.answer(String(frame.body)) });
      return;
    }
    const at = this.waiters.findIndex((w) => w.match(frame));
    if (at >= 0) {
      this.waiters.splice(at, 1)[0]!.resolve(frame);
      return;
    }
    this.frames.push(frame);
  }
}
