'use client';

import React, { useEffect, useId, useRef, useState } from 'react';

import { Check, Copy, ExternalLink, Eye, EyeOff } from 'lucide-react';

import { copyTextOf } from '@/lib/clipboard';
import { type MessageKey } from '@/lib/i18n';
import {
  AI_APPS,
  type AiApp,
  type AppCommands,
  appCommands,
  documentUrl,
  MCP_ADDRESS_EXAMPLE,
  MCP_ADDRESS_VARIABLE,
  MCP_CLIENT_ID,
  MCP_SCOPE,
  type McpDocument,
} from '@/lib/mcpGuide';
import {
  CONSOLE_ADDRESS_EXAMPLE,
  CONSOLE_ADDRESS_VARIABLE,
  type PreparedChanges,
} from '@/lib/preparedChange';

import { IconButton, Segmented } from '../controls';
import { useI18n } from '../I18nProvider';
import { useMcpAddress, usePreparedChanges } from '../mcpSettings';
import { useMe } from '../MeProvider';
import { Notice, PageHeader, PageIntro, Panel } from '../ui';

const QUESTIONS: MessageKey[] = [
  'aiApps.question.rejected',
  'aiApps.question.peak',
  'aiApps.question.change',
  'aiApps.question.rules',
];
const READS: MessageKey[] = ['aiApps.reads.rules', 'aiApps.reads.traffic', 'aiApps.reads.ranking'];
const HIDES: MessageKey[] = ['aiApps.hides.callers', 'aiApps.hides.admin', 'aiApps.hides.menus'];

type Trouble = [sign: MessageKey, help: MessageKey];

/** What a person sees and what helps, the most likely case first. */
const TROUBLES: Record<AiApp, Trouble[]> = {
  claude: [
    ['aiApps.expired', 'aiApps.expired.claude'],
    ['aiApps.unreachable.claude', 'aiApps.unreachableHelp.claude'],
    ['aiApps.denied', 'aiApps.deniedHelp'],
    ['aiApps.oldApp', 'aiApps.oldAppHelp'],
    ['aiApps.remote', 'aiApps.remote.claude'],
    ['aiApps.noClient', 'aiApps.noClientHelp'],
    ['aiApps.plainHttp', 'aiApps.plainHttpHelp'],
  ],
  codex: [
    ['aiApps.expired', 'aiApps.expired.codex'],
    ['aiApps.unreachable.codex', 'aiApps.unreachableHelp.codex'],
    ['aiApps.denied', 'aiApps.deniedHelp'],
    ['aiApps.remote', 'aiApps.remote.codex'],
    ['aiApps.noClient', 'aiApps.noClientHelp'],
  ],
  other: [
    ['aiApps.expired', 'aiApps.expired.other'],
    ['aiApps.unreachable.other', 'aiApps.unreachableHelp.other'],
    ['aiApps.denied', 'aiApps.deniedHelp'],
    ['aiApps.registration', 'aiApps.registrationHelp'],
    ['aiApps.redirect', 'aiApps.redirectHelp'],
    ['aiApps.noClient', 'aiApps.noClientHelp.other'],
  ],
};

const READ_ONLY: Trouble = ['aiApps.readOnly', 'aiApps.readOnlyHelp'];

/** Keeps flags and names with hyphens in one piece where a line ends. */
function Words({ text }: { text: string }) {
  return text.split(/(\s+)/).map((word, index) =>
    word.includes('-') && !word.includes('/') ? (
      <span key={index} className="whitespace-nowrap">
        {word}
      </span>
    ) : (
      word
    )
  );
}

/** Shows the parts of a text that stand between backticks as code. */
function Marked({ text }: { text: string }) {
  return text.split('`').map((part, index) =>
    index % 2 === 1 ? (
      <code
        key={index}
        translate="no"
        className="mono bg-panel2 text-fg rounded px-1 py-0.5 text-xs break-words"
      >
        <Words text={part} />
      </code>
    ) : (
      part
    )
  );
}

function Help({ text }: { text: MessageKey }) {
  const { t } = useI18n();
  return (
    <p className="text-fg2 max-w-3xl text-[13px] leading-relaxed">
      <Marked text={t(text)} />
    </p>
  );
}

function DocumentLink({ to, label }: { to: McpDocument; label: MessageKey }) {
  const { t, locale } = useI18n();
  return (
    <a
      href={documentUrl(locale, to)}
      target="_blank"
      rel="noreferrer"
      className="text-s1-text inline-flex items-center gap-1 rounded text-[13px] underline-offset-2 hover:underline"
    >
      {t(label)}
      <ExternalLink size={12} aria-hidden />
    </a>
  );
}

/** A command, a value or a question with a button that copies it. */
function CopyLine({ text, code = true }: { text: string; code?: boolean }) {
  const { t } = useI18n();
  const id = useId();
  const content = useRef<HTMLElement>(null);
  const [result, setResult] = useState<'copied' | 'selected' | null>(null);

  useEffect(() => {
    if (!result) return;
    // The hint to copy by hand stays longer, because the person still has to act on it.
    const timer = window.setTimeout(() => setResult(null), result === 'copied' ? 4000 : 15000);
    return () => window.clearTimeout(timer);
  }, [result]);

  const copy = async () => {
    if (content.current) setResult((await copyTextOf(content.current)) ? 'copied' : 'selected');
  };

  const Content = code ? 'code' : 'span';
  return (
    <div>
      <div className="border-line bg-bg flex items-start gap-2 rounded-md border py-1 pr-1 pl-3">
        <Content
          ref={content}
          id={id}
          translate={code ? 'no' : undefined}
          className={`text-fg min-w-0 flex-1 self-center py-1 [overflow-wrap:anywhere] ${code ? 'mono text-xs leading-5' : 'text-[13px] leading-5'}`}
        >
          {code ? <Words text={text} /> : text}
        </Content>
        <IconButton
          label={t(result === 'copied' ? 'common.copied' : 'common.copy')}
          icon={result === 'copied' ? Check : Copy}
          aria-describedby={id}
          onClick={() => void copy()}
          align="start"
          quiet
        />
      </div>
      <span role="status" className={result === 'selected' ? 'text-warn text-xs' : 'sr-only'}>
        {result === 'copied' && t('common.copied')}
        {result === 'selected' && t('common.copyByHand')}
      </span>
    </div>
  );
}

function Step({
  number,
  title,
  children,
}: {
  number: number;
  title: MessageKey;
  children: React.ReactNode;
}) {
  const { t } = useI18n();
  return (
    <li className="flex gap-3">
      <span className="bg-select text-s1-text num flex h-6 w-6 shrink-0 items-center justify-center rounded-full text-xs font-semibold">
        {number}
      </span>
      <div className="min-w-0 flex-1 space-y-2">
        <h3 className="text-fg text-[13px] leading-6 font-semibold">{t(title)}</h3>
        {children}
      </div>
    </li>
  );
}

const STEPS = 'space-y-5 px-3 pt-1 pb-4';

function ConnectSteps({ app, commands }: { app: 'claude' | 'codex'; commands: AppCommands }) {
  const check = (number: number) => (
    <Step number={number} title="aiApps.check">
      <CopyLine text={commands.list} />
      <Help text={`aiApps.checkHelp.${app}`} />
    </Step>
  );
  if (app === 'codex') {
    return (
      <ol className={STEPS}>
        <Step number={1} title="aiApps.addAndSignIn">
          <CopyLine text={commands.add} />
          <Help text="aiApps.addAndSignInHelp" />
          <Help text="aiApps.signInAgain.codex" />
        </Step>
        {check(2)}
      </ol>
    );
  }
  return (
    <ol className={STEPS}>
      <Step number={1} title="aiApps.add">
        <CopyLine text={commands.add} />
        <Help text="aiApps.addHelp" />
      </Step>
      <Step number={2} title="aiApps.signIn">
        <CopyLine text={commands.signIn} />
        <Help text="aiApps.signInHelp" />
        <Help text="aiApps.signInAgain.claude" />
      </Step>
      {check(3)}
    </ol>
  );
}

function ConnectionValues({ url }: { url: string }) {
  const { t } = useI18n();
  const rows: [MessageKey, React.ReactNode][] = [
    ['aiApps.value.address', <CopyLine key="address" text={url} />],
    ['aiApps.value.clientId', <CopyLine key="client" text={MCP_CLIENT_ID} />],
    ['aiApps.value.scope', <CopyLine key="scope" text={MCP_SCOPE} />],
    ['aiApps.value.secret', t('aiApps.value.noSecret')],
    ['aiApps.value.transport', 'Streamable HTTP'],
  ];
  return (
    <div className="space-y-4 px-3 pt-1 pb-4">
      <Help text="aiApps.valuesHelp" />
      <dl className="grid items-center gap-x-4 gap-y-2 sm:grid-cols-[max-content_minmax(0,1fr)]">
        {rows.map(([label, value]) => (
          <React.Fragment key={label}>
            <dt className="text-muted text-xs">{t(label)}</dt>
            <dd className="text-fg min-w-0 text-[13px] max-sm:mb-2">{value}</dd>
          </React.Fragment>
        ))}
      </dl>
      <Help text="aiApps.valuesNote" />
    </div>
  );
}

function SetupPanel({ invalid }: { invalid: boolean }) {
  const { t } = useI18n();
  return (
    <Panel title={t('aiApps.setup')} menu={false}>
      <div className="px-3 pt-1 pb-4">
        {invalid && (
          <Notice tone="bad">
            <Marked text={t('aiApps.setup.invalid')} />
          </Notice>
        )}
        <Help text="aiApps.setupHelp" />
        <div className="mt-2">
          <DocumentLink to="tryLocally" label="aiApps.setup.tryLink" />
        </div>
      </div>
      <ol className={STEPS}>
        <Step number={1} title="aiApps.setup.keycloak">
          <Help text="aiApps.setup.keycloakHelp" />
          <DocumentLink to="keycloak" label="aiApps.setup.keycloakLink" />
        </Step>
        <Step number={2} title="aiApps.setup.server">
          <Help text="aiApps.setup.serverHelp" />
          <DocumentLink to="install" label="aiApps.setup.serverLink" />
        </Step>
        <Step number={3} title="aiApps.setup.console">
          <CopyLine text={`${MCP_ADDRESS_VARIABLE}=${MCP_ADDRESS_EXAMPLE}`} />
          <Help text="aiApps.setup.consoleHelp" />
        </Step>
      </ol>
    </Panel>
  );
}

function QuestionsPanel() {
  const { t } = useI18n();
  return (
    <Panel title={t('aiApps.questions')} menu={false}>
      <div className="space-y-3 px-3 pt-1 pb-4">
        <ul className="space-y-2">
          {QUESTIONS.map((question) => (
            <li key={question}>
              <CopyLine text={t(question)} code={false} />
            </li>
          ))}
        </ul>
        <Help text="aiApps.questionsNote" />
      </div>
    </Panel>
  );
}

/** How a change gets from the app into Studio, or what an administrator does to allow that. */
function ChangesPanel({ changes }: { changes: PreparedChanges }) {
  const { t } = useI18n();
  return (
    <Panel title={t('aiApps.changes')} menu={false}>
      {changes === 'on' ? (
        <ol className={STEPS}>
          <Step number={1} title="aiApps.changes.ask">
            <CopyLine text={t('aiApps.changes.limit')} code={false} />
            <CopyLine text={t('aiApps.changes.new')} code={false} />
            <Help text="aiApps.changes.askHelp" />
          </Step>
          <Step number={2} title="aiApps.changes.open">
            <Help text="aiApps.changes.openHelp" />
          </Step>
          <Step number={3} title="aiApps.changes.save">
            <Help text="aiApps.changes.saveHelp" />
          </Step>
        </ol>
      ) : (
        <div className="space-y-3 px-3 pt-1 pb-4">
          {changes === 'wrong' && (
            <Notice tone="bad">
              <Marked text={t('aiApps.changes.wrong')} />
            </Notice>
          )}
          <Help text="aiApps.changes.off" />
          <CopyLine text={`${CONSOLE_ADDRESS_VARIABLE}=${CONSOLE_ADDRESS_EXAMPLE}`} />
        </div>
      )}
      <footer className="border-line border-t px-3 py-3">
        <DocumentLink to="changes" label="aiApps.changes.more" />
      </footer>
    </Panel>
  );
}

function AccessPanel() {
  const { t } = useI18n();
  const lists = [
    { title: 'aiApps.reads', items: READS, icon: Eye, color: 'text-ok' },
    { title: 'aiApps.hides', items: HIDES, icon: EyeOff, color: 'text-muted' },
  ] as const;
  return (
    <Panel title={t('aiApps.access')} menu={false}>
      <div className="space-y-3 px-3 pt-1 pb-4">
        <div className="grid gap-4 sm:grid-cols-2">
          {lists.map(({ title, items, icon: Icon, color }) => (
            <div key={title}>
              <h3 className="text-muted mb-2 text-xs font-semibold">{t(title)}</h3>
              <ul className="space-y-2">
                {items.map((item) => (
                  <li key={item} className="text-fg flex gap-2 text-[13px]">
                    <Icon size={14} aria-hidden className={`mt-0.5 shrink-0 ${color}`} />
                    {t(item)}
                  </li>
                ))}
              </ul>
            </div>
          ))}
        </div>
        <Help text="aiApps.accessViewer" />
        <DocumentLink to="access" label="aiApps.accessMore" />
      </div>
    </Panel>
  );
}

function TroublePanel({ app, changes }: { app: AiApp; changes: PreparedChanges }) {
  const { t } = useI18n();
  const troubles = changes === 'on' ? [...TROUBLES[app], READ_ONLY] : TROUBLES[app];
  return (
    <Panel title={t('aiApps.trouble')} menu={false}>
      <dl className="px-3 pt-1">
        {troubles.map(([sign, help]) => (
          <div
            key={sign}
            className="border-line grid gap-1 border-t py-3 first:border-t-0 first:pt-0 md:grid-cols-[minmax(0,1fr)_minmax(0,2fr)] md:gap-4"
          >
            <dt className="text-fg text-[13px] leading-relaxed font-medium">
              <Marked text={t(sign)} />
            </dt>
            <dd className="min-w-0">
              <Help text={help} />
            </dd>
          </div>
        ))}
      </dl>
      <footer className="border-line border-t px-3 py-3">
        <DocumentLink to="operations" label="aiApps.troubleMore" />
      </footer>
    </Panel>
  );
}

function RemovePanel({ commands }: { commands: AppCommands | null }) {
  const { t } = useI18n();
  return (
    <Panel title={t('aiApps.remove')} menu={false}>
      <div className="space-y-3 px-3 pt-1 pb-4">
        <Help text={commands ? 'aiApps.removeHelp' : 'aiApps.removeOther'} />
        {commands && (
          <>
            <CopyLine text={commands.signOut} />
            <CopyLine text={commands.remove} />
          </>
        )}
      </div>
    </Panel>
  );
}

/** Explains how to use FluxGate from an AI app through the MCP server. */
export function AiAppsScreen() {
  const { t } = useI18n();
  const { me, isAdmin } = useMe();
  const address = useMcpAddress();
  const changes = usePreparedChanges();
  const [app, setApp] = useState<AiApp>('claude');

  const url = address.state === 'ready' ? address.url : null;
  const commands = url && app !== 'other' ? appCommands(app, url) : null;

  return (
    <div>
      <PageHeader heading={false} title={t('aiApps.title')} />
      <PageIntro title={t('aiApps.title')}>
        {t(url && changes === 'on' ? 'aiApps.introChanges' : 'aiApps.intro')}
      </PageIntro>
      <div className="max-w-5xl space-y-4">
        {(url || isAdmin) && <Help text="aiApps.accessCompany" />}
        {url && me && !me.roles.includes('USER') && (
          <Notice tone="warn">
            <Marked text={t('aiApps.noUserRole')} />
          </Notice>
        )}
        {!url && !isAdmin && <Notice>{t('aiApps.notReady')}</Notice>}
        {!url && isAdmin && <SetupPanel invalid={address.state === 'invalid'} />}
        {url && (
          <>
            <div className="flex flex-wrap items-center gap-3">
              <span aria-hidden className="text-fg2 text-[13px] font-medium">
                {t('aiApps.app')}
              </span>
              <Segmented
                label={t('aiApps.app')}
                value={app}
                options={AI_APPS.map((value) => ({ value, label: t(`aiApps.app.${value}`) }))}
                onChange={setApp}
              />
            </div>
            <Panel title={t('aiApps.connect')} menu={false}>
              {app !== 'other' && commands ? (
                <ConnectSteps key={app} app={app} commands={commands} />
              ) : (
                <ConnectionValues url={url} />
              )}
            </Panel>
          </>
        )}
        <div className="grid gap-4 lg:grid-cols-2">
          <QuestionsPanel />
          <AccessPanel />
        </div>
        {url && (
          <>
            {(changes === 'on' || isAdmin) && <ChangesPanel changes={changes} />}
            <TroublePanel app={app} changes={changes} />
            <RemovePanel key={app} commands={commands} />
          </>
        )}
      </div>
    </div>
  );
}
