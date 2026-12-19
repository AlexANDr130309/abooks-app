import { Hono } from 'hono';
import { app as apiApp } from './app.js';

// Vercel detects Hono by the `hono` import in this entry file and deploys it
// as a single Node.js function. All routes are handled by the Hono app.
const app = new Hono();
app.route('/', apiApp);

export default app;
