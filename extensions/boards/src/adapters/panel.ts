import * as vscode from 'vscode';
import { errorText } from '../core/errors';
import { webviewHtml } from './webviewHtml';

export interface PanelSpec<In, Out> {
  viewType: string;
  title: string;
  script: string;
  parse: (raw: unknown) => In | undefined;
  /** Receives every message that passed validation. */
  onMessage: (message: In) => void | Promise<void>;
}

/** A webview panel that hands the host only messages that passed validation. */
export class WebviewHost<In, Out> implements vscode.Disposable {
  readonly panel: vscode.WebviewPanel;
  private readonly disposables: vscode.Disposable[] = [];
  private readonly disposeListeners: (() => void)[] = [];
  private disposed = false;

  constructor(
    context: vscode.ExtensionContext,
    private readonly output: vscode.OutputChannel,
    private readonly spec: PanelSpec<In, Out>,
    column: vscode.ViewColumn = vscode.ViewColumn.Active,
  ) {
    const dist = vscode.Uri.joinPath(context.extensionUri, 'dist');
    this.panel = vscode.window.createWebviewPanel(spec.viewType, spec.title, column, {
      enableScripts: true,
      retainContextWhenHidden: true,
      localResourceRoots: [dist],
    });
    this.panel.iconPath = vscode.Uri.joinPath(context.extensionUri, 'media', 'boards.svg');
    this.panel.webview.html = webviewHtml(this.panel.webview, dist, spec.title, spec.script);
    this.disposables.push(
      this.panel.onDidDispose(() => {
        for (const listener of this.disposeListeners.splice(0)) listener();
        this.dispose();
      }),
      this.panel.webview.onDidReceiveMessage((raw: unknown) => {
        const message = spec.parse(raw);
        if (!message) {
          output.appendLine(`${spec.viewType}: ignored an invalid message`);
          return;
        }
        Promise.resolve(spec.onMessage(message)).catch((error) =>
          output.appendLine(`${spec.viewType}: ${errorText(error)}`),
        );
      }),
    );
  }

  post(message: Out): void {
    void this.panel.webview.postMessage(message);
  }

  get visible(): boolean {
    return this.panel.visible;
  }

  setTitle(title: string): void {
    this.panel.title = title;
  }

  /** Runs before the host releases its own subscriptions, whether the user closed the panel or dispose() did. */
  onDidDispose(listener: () => void): void {
    this.disposeListeners.push(listener);
  }

  onDidChangeVisibility(listener: (visible: boolean) => void): void {
    let previous = this.panel.visible;
    this.disposables.push(
      this.panel.onDidChangeViewState(() => {
        const { visible } = this.panel;
        if (visible === previous) return;
        previous = visible;
        listener(visible);
      }),
    );
  }

  dispose(): void {
    if (this.disposed) return;
    this.disposed = true;
    this.panel.dispose();
    for (const listener of this.disposeListeners.splice(0)) listener();
    for (const d of this.disposables) d.dispose();
  }
}
