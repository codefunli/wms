// Minimal STOMP 1.2 client over a browser WebSocket (design doc 9.8). The app only listens: CONNECT with the access
// token, SUBSCRIBE, receive MESSAGE frames. Reconnects with back-off; before each attempt it asks for a fresh access
// token, because the server checks the token on CONNECT and the access token lives only 15 minutes.

type Handler = (body: unknown) => void;
type Options = {
  url: string;
  token: () => Promise<string | null>;
  onState?: (connected: boolean) => void;
};

export class StompClient {
  private ws: WebSocket | null = null;
  private subs = new Map<string, { destination: string; handler: Handler }>();
  private seq = 0;
  private connected = false;
  private stopped = false;
  private retry = 0;
  private timer: ReturnType<typeof setTimeout> | null = null;

  constructor(private opts: Options) {}

  start() {
    this.stopped = false;
    void this.open();
  }

  stop() {
    this.stopped = true;
    if (this.timer) clearTimeout(this.timer);
    this.ws?.close();
    this.ws = null;
    this.setConnected(false);
  }

  /** Returns an unsubscribe function. Subscriptions survive reconnects. */
  subscribe(destination: string, handler: Handler): () => void {
    const id = `sub-${++this.seq}`;
    this.subs.set(id, { destination, handler });
    if (this.connected) this.send("SUBSCRIBE", { id, destination });
    return () => {
      this.subs.delete(id);
      if (this.connected) this.send("UNSUBSCRIBE", { id });
    };
  }

  private async open() {
    const token = await this.opts.token();
    if (this.stopped) return;
    if (!token) return this.schedule();
    const ws = new WebSocket(this.opts.url);
    this.ws = ws;
    ws.onopen = () => this.send("CONNECT", { "accept-version": "1.2", host: location.hostname, Authorization: `Bearer ${token}`, "heart-beat": "0,0" });
    ws.onmessage = (e) => this.receive(String(e.data));
    ws.onclose = () => {
      if (this.ws === ws) this.ws = null;
      this.setConnected(false);
      this.schedule();
    };
  }

  private schedule() {
    if (this.stopped) return;
    // 1 s, 2 s, 4 s … up to 30 s, with jitter so a restarted server is not hit by every client at once
    const delay = Math.min(30_000, 1000 * 2 ** this.retry++) * (0.75 + Math.random() / 2);
    this.timer = setTimeout(() => void this.open(), delay);
  }

  private receive(data: string) {
    for (const raw of data.split("\0")) {
      const frame = raw.replace(/^\n+/, "");
      if (!frame) continue; // heart-beat
      const sep = frame.indexOf("\n\n");
      const head = (sep < 0 ? frame : frame.slice(0, sep)).split("\n");
      const body = sep < 0 ? "" : frame.slice(sep + 2);
      const headers = Object.fromEntries(head.slice(1).map((l) => [l.slice(0, l.indexOf(":")), l.slice(l.indexOf(":") + 1)]));
      switch (head[0]) {
        case "CONNECTED":
          this.retry = 0;
          this.setConnected(true);
          this.subs.forEach((s, id) => this.send("SUBSCRIBE", { id, destination: s.destination }));
          break;
        case "MESSAGE": {
          const sub = this.subs.get(headers.subscription);
          if (!sub) break;
          let parsed: unknown = body;
          try {
            parsed = JSON.parse(body);
          } catch {
            // not JSON: hand over the text
          }
          sub.handler(parsed);
          break;
        }
        case "ERROR":
          // Expired token or a refused subscription: the server closes the socket; onclose reconnects
          this.ws?.close();
          break;
      }
    }
  }

  private send(command: string, headers: Record<string, string>) {
    if (this.ws?.readyState !== WebSocket.OPEN) return;
    const lines = Object.entries(headers).map(([k, v]) => `${k}:${v}`);
    this.ws.send(`${command}\n${lines.join("\n")}\n\n\0`);
  }

  private setConnected(v: boolean) {
    if (this.connected === v) return;
    this.connected = v;
    this.opts.onState?.(v);
  }
}
