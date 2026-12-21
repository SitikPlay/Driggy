import { Pool } from "pg";
import { attachDatabasePool } from "@neon/functions";
import { handleRequest } from "./handler.ts";

const pool = new Pool({
  connectionString: process.env.DATABASE_URL,
  max: 5,
});
attachDatabasePool(pool);

export default {
  async fetch(request: Request): Promise<Response> {
    try {
      return await handleRequest(request, {
        query: (sql, params) => pool.query(sql, params),
        env: {
          AI_API_KEY: process.env.AI_API_KEY,
          AI_MODEL: process.env.AI_MODEL,
          ADMIN_SECRET: process.env.ADMIN_SECRET,
          RELAY_SHARED_SECRET: process.env.RELAY_SHARED_SECRET,
        },
      });
    } catch (err) {
      console.error("Driggy Neon Function error:", err);
      return new Response(
        JSON.stringify({
          error: "Внутренняя ошибка сервиса Driggy API.",
        }),
        { status: 500, headers: { "Content-Type": "application/json; charset=utf-8" } },
      );
    }
  },
};
