# Linux VPS release

Use a Linux server with Docker Engine and Compose v2 supporting --wait, Bash, OpenSSL and curl. Point an A record at the server. Only publish an AAAA record if IPv6 works. Allow inbound TCP 80 and 443 for Caddy, and retain SSH access. Use a dedicated hostname. No Java or Maven installation is required on the server.

Upload Tomato-Live-VPS.tar.gz over SSH, then run on the server with your real hostname.

```bash
mkdir -p ~/tomato-live
tar -xzf Tomato-Live-VPS.tar.gz -C ~/tomato-live
cd ~/tomato-live
bash deploy.sh api.example.com
```

The script creates a private .env once, validates Compose, starts the services and checks HTTPS health and Swagger. Keep a secure backup of .env and the database. Only the proxy publishes host ports. Use docker compose ps and docker compose logs --tail 100 backend caddy for diagnosis. Avoid sharing logs that contain secrets or personal data.

For competition evaluation only, use a separate instance with synthetic data. Edit .env to set EVAL_ENABLED=true and PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test. Add AI_API_KEY for live model calls if available. Run the same script again. The public evaluation endpoint can create users, and the evaluation payment key is public. Do not use those settings for real orders.

For an upgrade, keep the old archive, back up PostgreSQL and extract the new release into the same directory. Run docker compose up -d --force-recreate --no-deps backend after replacing the JAR, then rerun deploy.sh. Check Flyway compatibility before rollback. Use docker compose down to stop the stack without removing volumes. Never discard volumes during routine upgrades.
