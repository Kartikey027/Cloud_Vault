/**
 * Starts a browser download of `url`. The API issues the URL for one file after checking that the
 * user may download it, and it expires within minutes, so it is used at once and never stored.
 */
export function startDownload(url: string, fileName: string): void {
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = fileName;
  anchor.rel = 'noopener';
  anchor.hidden = true;
  document.body.append(anchor);
  anchor.click();
  anchor.remove();
}
