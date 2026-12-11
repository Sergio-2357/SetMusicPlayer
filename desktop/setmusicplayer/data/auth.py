"""Google sign-in for the PC (SYNC §8): the installed-app OAuth flow with a
loopback redirect. The Desktop client comes from `client_secret.json`
(docs/SETUP.md §4); the refresh token is kept in `token.json`."""

from __future__ import annotations

import asyncio
import json
from pathlib import Path

from google.auth.exceptions import GoogleAuthError, RefreshError
from google.auth.transport.requests import Request
from google.oauth2.credentials import Credentials
from google_auth_oauthlib.flow import InstalledAppFlow

from ..sync.drive import DriveError, SignInRequiredError
from .files import write_text_atomic

SCOPES = ["https://www.googleapis.com/auth/drive.file"]
SIGN_IN_TIMEOUT_S = 300


class MissingClientError(DriveError):
    """`client_secret.json` is missing or not a Desktop client."""


class GoogleAuth:
    """A `TokenSource` over token.json. Every blocking call runs in a worker thread."""

    def __init__(self, client_secret: Path, token_file: Path) -> None:
        self.client_secret = client_secret
        self.token_file = token_file
        self._creds: Credentials | None = None

    @property
    def signed_in(self) -> bool:
        return self.token_file.exists()

    def check_client(self) -> None:
        """Raises `MissingClientError` with a message the Settings page can show."""
        if not self.client_secret.exists():
            raise MissingClientError(
                f"Put the Desktop client file at {self.client_secret} (see docs/SETUP.md §4)"
            )
        try:
            data = json.loads(self.client_secret.read_text(encoding="utf-8"))
        except (OSError, ValueError) as e:
            raise MissingClientError(f"{self.client_secret.name} can't be read: {e}") from e
        if "installed" not in data:
            raise MissingClientError(
                f"{self.client_secret.name} is not a Desktop app client (see docs/SETUP.md §4)"
            )

    async def sign_in(self) -> None:
        """Opens Google's sign-in page in the browser and waits for the answer."""
        self.check_client()
        creds = await asyncio.to_thread(self._run_flow)
        write_text_atomic(self.token_file, creds.to_json())
        self._creds = creds

    def _run_flow(self) -> Credentials:
        flow = InstalledAppFlow.from_client_secrets_file(str(self.client_secret), SCOPES)
        try:
            creds = flow.run_local_server(
                host="127.0.0.1",
                port=0,
                open_browser=True,
                timeout_seconds=SIGN_IN_TIMEOUT_S,
                prompt="consent",  # always hands out a refresh token, also on a second sign-in
                authorization_prompt_message="",
                success_message=(
                    "SetMusicPlayer is signed in to Google Drive. You can close this tab."
                ),
            )
        except (GoogleAuthError, ValueError) as e:
            raise SignInRequiredError(f"Google sign-in failed: {e}") from e
        except AttributeError as e:  # the local server timed out without an answer
            raise SignInRequiredError("Google sign-in was not finished") from e
        if not isinstance(creds, Credentials):
            raise SignInRequiredError("Google sign-in gave no credentials")
        return creds

    def sign_out(self) -> None:
        """Forgets the token on this PC (Drive keeps everything)."""
        self.token_file.unlink(missing_ok=True)
        self._creds = None

    async def token(self) -> str:
        creds = self._creds
        if creds is None:
            if not self.token_file.exists():
                raise SignInRequiredError()
            try:
                creds = Credentials.from_authorized_user_file(str(self.token_file), SCOPES)
            except (OSError, ValueError) as e:
                raise SignInRequiredError(f"token.json can't be read: {e}") from e
            self._creds = creds
        if not creds.valid:
            await asyncio.to_thread(self._refresh, creds)
        return str(creds.token)

    def _refresh(self, creds: Credentials) -> None:
        try:
            creds.refresh(Request())
        except RefreshError as e:
            raise SignInRequiredError(f"Google asks to sign in again ({e})") from e
        except GoogleAuthError as e:
            raise DriveError(f"no connection to Google ({e})") from e
        write_text_atomic(self.token_file, creds.to_json())

    async def invalidate(self, token: str) -> None:
        if self._creds is not None and self._creds.token == token:
            self._creds.token = None  # forces a refresh next time
