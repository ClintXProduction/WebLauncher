-- Run this once in Supabase -> SQL Editor

create table public.apps (
  id         uuid primary key default gen_random_uuid(),
  name       text not null,
  package    text,            -- Android package, e.g. com.whatsapp (opens if installed)
  url        text,            -- fallback link (store page, website, APK download)
  icon_url   text,
  category   text default 'General',
  sort_order int  default 0,
  visible    boolean default true,
  created_at timestamptz default now(),
  constraint has_target check (package is not null or url is not null)
);

create table public.admins (email text primary key);
-- >>> put YOUR admin email here (same one you create in Auth -> Users) <<<
insert into public.admins values ('you@example.com');

alter table public.apps   enable row level security;
alter table public.admins enable row level security;   -- no policies = clients can't read it

create or replace function public.is_admin() returns boolean
language sql security definer set search_path = public stable as $$
  select exists (select 1 from public.admins where email = (auth.jwt() ->> 'email'))
$$;

-- everyone (the launcher) can read visible apps
create policy "public read visible" on public.apps
  for select using (visible = true);

-- only admins can read everything / insert / update / delete
create policy "admin all" on public.apps
  for all to authenticated
  using (public.is_admin()) with check (public.is_admin());

-- sample rows
insert into public.apps (name, package, url, category, sort_order) values
  ('WhatsApp', 'com.whatsapp', 'https://www.whatsapp.com', 'Social', 1),
  ('YouTube',  'com.google.android.youtube', 'https://m.youtube.com', 'Media', 2);
