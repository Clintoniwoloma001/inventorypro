# InventryPro - Platform Credentials & Setup Guide

> Current status and next steps: [docs/HANDOVER.md](docs/HANDOVER.md). Never put real passwords or keys here; this repository is public.
This file helps the next coding agent quickly relogin to GitHub, Vercel, and Supabase
and continue building the InventoryPro project.

## GITHUB
Repository: https://github.com/Clintoniwoloma001/inventorypro
Authenticated user: Clintoniwoloma001
GitHub CLI (gh) token: [GET_FROM_KEYCHAIN_OR_RELOGIN]
Token scopes: gist, read:org, repo

To relogin to GitHub:
gh auth login --with-token
  (paste your token when prompted, or get it from macOS keychain)

To verify:
gh auth status

To push changes:
git add -A
git commit -m "Your message"
git push origin main

## VERCEL
CLI version: 62.2.0
Logged in as: tamunosikiiwolomaclinton-6997
Active team: imaginr (CLINTON_THE_IMAGINR)
Team plan: Hobby

To relogin to Vercel:
vercel login

To link this project to Vercel:
vercel link

To deploy frontend:
vercel --prod

## SUPABASE
CLI version: 3.5.0
CLI initialized: supabase init has been run
Config file: supabase/config.toml

To relogin to Supabase:
supabase login

To link a Supabase project:
supabase link --project-ref <PROJECT_REF>

## QUICK START FOR NEXT AGENT
cd /Users/clintioniwolomaimaginr/Developer/InventoryPro

# Relogin to all platforms
gh auth login --with-token
vercel login
supabase login

# Pull latest changes
git pull origin main

# Install frontend dependencies
cd apps/web && npm install

# Link Vercel (optional)
vercel link

# Link Supabase (requires project created at supabase.com/dashboard)
supabase link --project-ref <YOUR_PROJECT_REF>

# Build
cd /Users/clintioniwolomaimaginr/Developer/InventoryPro/apps/web && npm run build

## SECURITY REMINDER
- NEVER commit .env or .env.production files
- Only .env.example is safe to commit
- Never commit real tokens - use placeholders in CREDENTIALS.md
