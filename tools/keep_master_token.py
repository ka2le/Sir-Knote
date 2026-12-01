"""Run locally: py -3.11 -m pip install gpsoauth==3.0.1; py -3.11 tools/keep_master_token.py"""
import getpass
import secrets

import gpsoauth


def main():
    print("Copy oauth_token from https://accounts.google.com/EmbeddedSetup after signing in.")
    email = input("Google email: ").strip()
    cookie = getpass.getpass("oauth_token cookie (hidden): ").strip()
    if not email or not cookie:
        raise SystemExit("Email and oauth_token are required.")
    try:
        response = gpsoauth.exchange_token(email, cookie, secrets.token_hex(8))
    except Exception:
        raise SystemExit("Token exchange failed. Check your connection and try again with a fresh cookie.") from None
    token = response.get("Token")
    if not token:
        # Do not dump Google's response: it can contain sensitive data.
        raise SystemExit("Google did not return a master token. Sign in again and copy a fresh oauth_token cookie.")
    print("\nPaste this master token into Sir Knote → Playground → Google Keep:")
    print(token)
    print("\nTreat this token like your Google password. Do not paste it into chat.")


if __name__ == "__main__":
    main()
