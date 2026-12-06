# Web Launcher + Supabase admin

## One-time Supabase setup
1. Create a project at supabase.com.
2. SQL Editor -> paste `supabase.sql` (change `you@example.com` to your email) -> Run.
3. Authentication -> Users -> Add user: same email + a password (tick auto-confirm).
   Authentication -> Sign In / Providers -> turn OFF "Allow new users to sign up".
4. Project Settings -> API: copy the Project URL and the **anon** key.
   Paste them into BOTH:
   - `admin/admin.html`  (SUPABASE_URL, SUPABASE_ANON_KEY)
   - `app/src/main/assets/index.html`  (SB_URL, SB_KEY)
   Never use the service_role key.

## Admin panel
`admin/admin.html` is a normal web page (not part of the APK).
Deploy the `admin` folder to Vercel (Project -> Root Directory = `admin`), then open
`https://your-project.vercel.app/admin.html`, sign in, add/edit/hide/delete apps.
The launcher picks changes up the next time it opens (cached for offline).

## Launcher
Each entry has a package (opens the app if installed) and/or a link (fallback: store page, website, APK download).
Push to GitHub -> Actions -> Build APK -> install -> Home -> Web Launcher -> Always.
