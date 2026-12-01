# CloudSync – UI/UX Design and User Flows

**Status:** Draft v0.1 (Phase 0). Stack: plain HTML, CSS, JavaScript (no framework).

## 1. Design principles
- Simple and fast: the common actions (upload, find, download) take at most two clicks.
- Clear feedback: progress, success, and error states are always visible.
- Safe by default: destructive actions need confirmation.
- Accessible: keyboard navigable, labeled form fields, sufficient contrast, responsive down to tablet width.

## 2. Pages and screens

| Screen | Route | Purpose |
|---|---|---|
| Login | `/login.html` | Email and password sign-in |
| Register | `/register.html` | Create an account |
| Dashboard / File browser | `/index.html` | Main workspace |
| (Modal) Upload | on dashboard | Choose or drag files, show progress |
| (Modal) Rename / Move | on dashboard | Edit metadata |
| (Modal) Confirm delete | on dashboard | Confirmation |
| Trash | section of dashboard | Restore or permanently delete |

## 3. Dashboard layout (text wireframe)

```
+-----------------------------------------------------------------+
| CloudSync            [ Search files...        ]   user@x.com [v] |
+-------------+---------------------------------------------------+
| + Upload    |  Home > Projects > 2026                           |
| + New folder|  [New folder] [Upload]        View: list | grid    |
|             |  +----------------------------------------------+ |
| My files    |  | Name          Type    Size    Uploaded   ...  | |
| Trash       |  | [folder] Docs         --      2026-11-02  ... | |
|             |  | report.pdf    PDF     2.1 MB  2026-11-29  ... | |
| Storage     |  | photo.png     PNG     800 KB  2026-11-30  ... | |
| [=====   ]  |  +----------------------------------------------+ |
| 340MB/1GB   |  Pagination: < 1 2 3 >                            |
+-------------+---------------------------------------------------+
```

## 4. User flows

### 4.1 Register and log in
1. User opens the register page, enters email and password (with strength hint).
2. Client validates format. The server validates again.
3. On success the user is redirected to login (or logged in directly).
4. On login the JWT is stored client-side and sent in the `Authorization: Bearer` header.
5. Expired or invalid token redirects to login with a message.

### 4.2 Upload
1. User clicks Upload or drags files onto the page.
2. Client checks size and type against the limits.
3. Progress bar per file. User can cancel.
4. Success adds the file to the list. A duplicate warning appears if the content already exists, with options to keep both or discard.
5. Errors (quota exceeded, type not allowed, too large) show a clear message.

### 4.3 Browse, search, organize
1. Folder navigation through breadcrumbs. Clicking a folder opens it.
2. Search box filters by name. Filters for type and date range.
3. Rename or move through the row menu or a modal.
4. Sort by name, size, or date.

### 4.4 Download
Click the file or the download icon. The browser streams the file.

### 4.5 Delete and restore
1. Delete asks for confirmation and moves the file to Trash.
2. Trash lists deleted files with Restore and Delete permanently.
3. Permanent delete removes the MinIO object and updates usage.

### 4.6 Storage usage
Sidebar meter shows used and total quota. It turns amber at 80% and red at 95%.

## 5. States to design
Empty folder, loading, error, offline or server unavailable, quota full, session expired.

## 6. Visual style
- Neutral palette with one accent color, system font stack.
- Consistent spacing scale (4/8/16/24 px).
- Light theme first. Dark mode is optional later.

## 7. Frontend structure (planned)
```
frontend/
  index.html  login.html  register.html
  css/styles.css
  js/api.js      # fetch wrapper, token handling, error mapping
  js/auth.js     # login, register, logout
  js/files.js    # list, search, rename, delete
  js/upload.js   # upload with progress
  js/ui.js       # modals, toasts
```

## 8. Security notes for the UI
- Escape all user-provided text before inserting into the DOM (prevents XSS).
- Prefer `textContent` over `innerHTML`.
- Token storage trade-offs (memory or sessionStorage vs localStorage) will be discussed in Phase 13.
