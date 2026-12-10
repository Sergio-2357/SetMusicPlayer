"""Pure business logic shared (by specification) with the Android app.

Nothing in this package does I/O except `fingerprint.FileSource`, which only
reads the file it is given. Every rule here is specified in /spec and tested
against /spec/testcases.
"""

FORMAT_VERSION = 1
