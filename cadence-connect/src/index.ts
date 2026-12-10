export interface Env {
  ACCOUNT_ROOMS: DurableObjectNamespace;
}

interface DeviceAttachment {
  deviceId: string;
  deviceName: string;
  platform: string;
  isPlaying: boolean;
  trackTitle?: string;
  trackArtist?: string;
  trackId?: string;
  positionMs?: number;
  updatedAt: number;
}

export class AccountRoom implements DurableObject {
  private state: DurableObjectState;
  private env: Env;

  constructor(state: DurableObjectState, env: Env) {
    this.state = state;
    this.env = env;
  }

  private async appendDebugLog(entry: Record<string, unknown>): Promise<void> {
    const existing = ((await this.state.storage.get("debug_logs")) as Record<string, unknown>[] | undefined) ?? [];
    existing.push(entry);
    if (existing.length > 200) {
      existing.splice(0, existing.length - 200);
    }
    await this.state.storage.put("debug_logs", existing);
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);

    if (url.pathname === "/debug-log" && request.method === "POST") {
      try {
        const entry = (await request.json()) as Record<string, unknown>;
        await this.appendDebugLog({
          ts: typeof entry.ts === "number" ? entry.ts : Date.now(),
          ...entry,
        });
        return Response.json({ ok: true }, { headers: { "Access-Control-Allow-Origin": "*" } });
      } catch {
        return new Response("Invalid JSON", { status: 400, headers: { "Access-Control-Allow-Origin": "*" } });
      }
    }

    if (url.pathname === "/debug-logs" && request.method === "GET") {
      const logs = ((await this.state.storage.get("debug_logs")) as Record<string, unknown>[] | undefined) ?? [];
      return Response.json({ logs });
    }

    if (url.pathname === "/debug-logs" && request.method === "DELETE") {
      await this.state.storage.delete("debug_logs");
      return Response.json({ ok: true });
    }

    if (url.pathname === "/resolver-config" && request.method === "GET") {
      const config = (await this.state.storage.get("resolver_config")) ?? null;
      return Response.json({ config });
    }

    if (url.pathname === "/resolver-config" && request.method === "PUT") {
      try {
        const body = await request.json();
        await this.state.storage.put("resolver_config", body);
        return Response.json({ ok: true, config: body });
      } catch {
        return new Response("Invalid JSON", { status: 400 });
      }
    }

    if (url.pathname === "/remote-action" && request.method === "GET") {
      const action = (await this.state.storage.get("remote_action")) ?? null;
      return Response.json({ action });
    }

    if (url.pathname === "/remote-action" && request.method === "POST") {
      try {
        const body = (await request.json()) as Record<string, unknown>;
        const target = typeof body.targetDeviceId === "string" ? body.targetDeviceId.trim() : "";
        if (!target && body.allowBroadcast !== true) {
          return new Response("Missing targetDeviceId", { status: 400 });
        }
        const actionObj = { id: Date.now(), ...body };
        await this.state.storage.put("remote_action", actionObj);
        return Response.json({ ok: true, action: actionObj });
      } catch {
        return new Response("Invalid JSON", { status: 400 });
      }
    }

    if (url.pathname === "/app-update" && request.method === "PUT") {
      const bytes = new Uint8Array(await request.arrayBuffer());
      const chunkSize = 524288;
      const chunkCount = Math.ceil(bytes.length / chunkSize);
      const oldMeta = (await this.state.storage.get("app_update_meta")) as { chunkCount?: number } | undefined;
      for (let i = 0; i < chunkCount; i++) {
        const start = i * chunkSize;
        const end = Math.min(bytes.length, start + chunkSize);
        await this.state.storage.put(`app_update_chunk_${i}`, bytes.slice(start, end));
      }
      if (oldMeta?.chunkCount && oldMeta.chunkCount > chunkCount) {
        for (let i = chunkCount; i < oldMeta.chunkCount; i++) {
          await this.state.storage.delete(`app_update_chunk_${i}`);
        }
      }
      await this.state.storage.put("app_update_meta", {
        totalBytes: bytes.length,
        chunkCount,
        updatedAt: Date.now(),
      });
      return Response.json({ ok: true, totalBytes: bytes.length, chunkCount });
    }

    if (url.pathname === "/app-update" && request.method === "GET") {
      const meta = (await this.state.storage.get("app_update_meta")) as { totalBytes: number; chunkCount: number } | undefined;
      if (!meta || !meta.totalBytes || !meta.chunkCount) {
        return new Response("No app update uploaded", { status: 404 });
      }
      const out = new Uint8Array(meta.totalBytes);
      let offset = 0;
      for (let i = 0; i < meta.chunkCount; i++) {
        const chunk = (await this.state.storage.get(`app_update_chunk_${i}`)) as Uint8Array | undefined;
        if (!chunk) return new Response("Corrupt update chunk", { status: 500 });
        out.set(chunk, offset);
        offset += chunk.length;
      }
      return new Response(out, {
        headers: {
          "Content-Type": "application/zip",
          "Content-Disposition": "attachment; filename=Cadence-macOS.zip",
        },
      });
    }

    if (request.headers.get("Upgrade") !== "websocket") {
      return new Response("Expected WebSocket", { status: 426 });
    }

    const deviceId = url.searchParams.get("deviceId") || crypto.randomUUID();
    const deviceName = url.searchParams.get("deviceName") || "Cadence Device";
    const platform = url.searchParams.get("platform") || "apple";

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);

    // Close any stale socket with the same deviceId
    for (const existing of this.state.getWebSockets()) {
      const meta = existing.deserializeAttachment() as DeviceAttachment | null;
      if (meta?.deviceId === deviceId) {
        try {
          existing.close(1000, "Replaced by new connection");
        } catch {}
      }
    }

    const attachment: DeviceAttachment = {
      deviceId,
      deviceName,
      platform,
      isPlaying: false,
      updatedAt: Date.now(),
    };

    this.state.acceptWebSocket(server);
    server.serializeAttachment(attachment);

    // Broadcast updated device roster to everyone in the account room
    this.broadcastRoster();

    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    if (typeof message !== "string") return;
    let payload: any;
    try {
      payload = JSON.parse(message);
    } catch {
      return;
    }

    const sender = ws.deserializeAttachment() as DeviceAttachment | null;
    if (!sender) return;

    switch (payload.type) {
      case "state_update": {
        const updated: DeviceAttachment = {
          ...sender,
          isPlaying: Boolean(payload.isPlaying),
          trackTitle: payload.trackTitle ?? sender.trackTitle,
          trackArtist: payload.trackArtist ?? sender.trackArtist,
          trackId: payload.trackId ?? sender.trackId,
          positionMs: typeof payload.positionMs === "number" ? payload.positionMs : sender.positionMs,
          updatedAt: Date.now(),
        };
        ws.serializeAttachment(updated);
        this.broadcastRoster();
        break;
      }

      case "handoff": {
        const targetId = payload.targetDeviceId as string | undefined;
        if (!targetId) return;
        for (const sock of this.state.getWebSockets()) {
          const meta = sock.deserializeAttachment() as DeviceAttachment | null;
          if (meta?.deviceId === targetId) {
            try {
              sock.send(
                JSON.stringify({
                  type: "handoff",
                  fromDeviceId: sender.deviceId,
                  fromDeviceName: sender.deviceName,
                  state: payload.state,
                })
              );
            } catch {}
          }
        }
        break;
      }

      case "remote_command": {
        const targetId = payload.targetDeviceId as string | undefined;
        if (!targetId) return;
        for (const sock of this.state.getWebSockets()) {
          const meta = sock.deserializeAttachment() as DeviceAttachment | null;
          if (meta?.deviceId === targetId) {
            try {
              sock.send(
                JSON.stringify({
                  type: "remote_command",
                  fromDeviceId: sender.deviceId,
                  command: payload.command,
                  positionMs: payload.positionMs,
                })
              );
            } catch {}
          }
        }
        break;
      }

      case "ping": {
        try {
          ws.send(JSON.stringify({ type: "pong" }));
        } catch {}
        break;
      }

      case "debug_log": {
        const entry: Record<string, unknown> = {
          ts: Date.now(),
          deviceId: sender.deviceId,
          deviceName: sender.deviceName,
          platform: sender.platform,
          level: payload.level ?? "info",
          category: payload.category ?? "general",
          message: String(payload.message ?? ""),
          meta: payload.meta ?? {},
        };
        await this.appendDebugLog(entry);
        try {
          const globalId = this.env.ACCOUNT_ROOMS.idFromName("__debug__");
          const globalStub = this.env.ACCOUNT_ROOMS.get(globalId);
          await globalStub.fetch("http://internal/debug-log", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(entry),
          });
        } catch {}
        break;
      }
    }
  }

  async webSocketClose(ws: WebSocket): Promise<void> {
    try {
      ws.close();
    } catch {}
    this.broadcastRoster();
  }

  async webSocketError(ws: WebSocket): Promise<void> {
    try {
      ws.close();
    } catch {}
    this.broadcastRoster();
  }

  private broadcastRoster(): void {
    const devices: DeviceAttachment[] = [];
    for (const sock of this.state.getWebSockets()) {
      const meta = sock.deserializeAttachment() as DeviceAttachment | null;
      if (meta) devices.push(meta);
    }
    const msg = JSON.stringify({ type: "roster", devices });
    for (const sock of this.state.getWebSockets()) {
      try {
        sock.send(msg);
      } catch {}
    }
  }
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: {
          "Access-Control-Allow-Origin": "*",
          "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE, OPTIONS",
          "Access-Control-Allow-Headers": "Content-Type",
        },
      });
    }
    const url = new URL(request.url);
    if (url.pathname === "/health") {
      return Response.json({ ok: true, service: "cadence-connect" });
    }
    if (url.pathname === "/connect") {
      const accountKey = url.searchParams.get("accountKey")?.trim();
      if (!accountKey || accountKey.length < 8) {
        return new Response("Missing accountKey", { status: 400 });
      }
      const id = env.ACCOUNT_ROOMS.idFromName(accountKey);
      const stub = env.ACCOUNT_ROOMS.get(id);
      return stub.fetch(request);
    }
    if (url.pathname === "/debug-log" && request.method === "POST") {
      const key = url.searchParams.get("accountKey")?.trim() || "__debug__";
      const id = env.ACCOUNT_ROOMS.idFromName(key);
      const stub = env.ACCOUNT_ROOMS.get(id);
      return stub.fetch(request);
    }
    if (url.pathname === "/debug-logs" && (request.method === "GET" || request.method === "DELETE")) {
      const key = url.searchParams.get("accountKey")?.trim() || "__debug__";
      const id = env.ACCOUNT_ROOMS.idFromName(key);
      const stub = env.ACCOUNT_ROOMS.get(id);
      return stub.fetch(request);
    }
    if (url.pathname === "/resolver-config" && (request.method === "GET" || request.method === "PUT")) {
      const id = env.ACCOUNT_ROOMS.idFromName("__debug__");
      const stub = env.ACCOUNT_ROOMS.get(id);
      return stub.fetch(request);
    }
    if (url.pathname === "/remote-action" && (request.method === "GET" || request.method === "POST")) {
      const id = env.ACCOUNT_ROOMS.idFromName("__debug__");
      const stub = env.ACCOUNT_ROOMS.get(id);
      return stub.fetch(request);
    }
    if (url.pathname === "/app-update" && (request.method === "GET" || request.method === "PUT")) {
      const id = env.ACCOUNT_ROOMS.idFromName("__debug__");
      const stub = env.ACCOUNT_ROOMS.get(id);
      return stub.fetch(request);
    }
    return new Response("Cadence Connect Relay", { status: 200 });
  },
};
