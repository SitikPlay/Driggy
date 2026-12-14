import { Pool } from "pg";
import { attachDatabasePool } from "@neon/functions";
import { PutObjectCommand, S3Client } from "@aws-sdk/client-s3";
import { handleRequest } from "./handler.ts";

const AD_CLIPS_BUCKET = "drg-ad-clips";

const pool = new Pool({
  connectionString: process.env.DATABASE_URL,
  max: 5,
});
attachDatabasePool(pool);

let s3Client: S3Client | null = null;
function getS3Client(): S3Client | null {
  if (!process.env.AWS_ENDPOINT_URL_S3 || !process.env.AWS_ACCESS_KEY_ID) {
    return null;
  }
  if (!s3Client) {
    s3Client = new S3Client({ forcePathStyle: true });
  }
  return s3Client;
}

export default {
  async fetch(request: Request): Promise<Response> {
    try {
      return await handleRequest(request, {
        query: (sql, params) => pool.query(sql, params),
        uploadClip: async (key, bytes, contentType) => {
          const client = getS3Client();
          if (!client) return;
          await client.send(
            new PutObjectCommand({
              Bucket: AD_CLIPS_BUCKET,
              Key: key,
              Body: bytes,
              ContentType: contentType,
            }),
          );
        },
        env: {
          AI_API_KEY: process.env.AI_API_KEY,
          AI_MODEL: process.env.AI_MODEL,
          ADMIN_SECRET: process.env.ADMIN_SECRET,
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
