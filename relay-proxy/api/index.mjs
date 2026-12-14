import { forwardNodeHttp } from "../src/relay.mjs";

export const config = {
  api: {
    bodyParser: false,
  },
};

export default async function handler(req, res) {
  await forwardNodeHttp(req, res);
}
