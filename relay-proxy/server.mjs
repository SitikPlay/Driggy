import http from "node:http";
import { forwardNodeHttp } from "./src/relay.mjs";

const port = Number(process.env.PORT || 8787);

const server = http.createServer((req, res) => {
  forwardNodeHttp(req, res).catch(() => {
    if (!res.headersSent) {
      res.statusCode = 500;
      res.setHeader("Content-Type", "application/json; charset=utf-8");
      res.end(JSON.stringify({ error: "Ошибка relay-сервера." }));
    }
  });
});

server.listen(port, "0.0.0.0", () => {
  console.log(`Driggy relay listening on :${port}`);
});
