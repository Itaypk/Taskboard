/** The server's key in a client's config: the instance name as a slug ("Backlog.fyi" → "backlog-fyi"). */
export function mcpServerKey(appName: string): string {
    const slug = appName.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
    return slug || 'backlog';
}
