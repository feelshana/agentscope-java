import React, { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import Icon from './Icon';
import { toast } from './Toast';
import { openKnowledgeWorkspace } from '../pages/configure/knowledgeWorkspaceRoutes';
import {
  dashboardCreateHref,
  formatModelingFeedbackText,
  modelingHandoffLinks,
  type QueryGuidancePayload,
} from '../utils/queryGuidance';
import { copyText } from '../utils/clipboard';

export default function QueryGuidanceCard({
  payload,
  userQuestion,
}: {
  payload: QueryGuidancePayload;
  userQuestion?: string;
}) {
  const navigate = useNavigate();
  const [copied, setCopied] = useState(false);

  if (payload.type === 'dashboard_handoff') {
    const createHref = dashboardCreateHref(payload);
    return (
      <section className="da-guidance-card is-dashboard" aria-label="前往创建仪表盘">
        <div className="da-guidance-head">
          <span className="da-guidance-icon" aria-hidden="true">
            <Icon name="chart" size="sm" />
          </span>
          <div className="da-guidance-title-wrap">
            <div className="da-guidance-meta-row">
              <span className="da-guidance-eyebrow">仪表盘工作台</span>
              {payload.groupName && (
                <span className="da-guidance-badge" title={payload.groupName}>
                  <Icon name="book" size="sm" />
                  <span>{payload.groupName}</span>
                </span>
              )}
            </div>
            <strong>{payload.title}</strong>
            <p className="da-guidance-desc">独立工作台支持多图表整页布局、自动校验与发布共享，点击即可自动带入当前分析主题与需求。</p>
          </div>
        </div>
        {payload.highlights && payload.highlights.length > 0 && (
          <ul className="da-guidance-tags" aria-label="建议看板板块">
            {payload.highlights.map(item => <li key={item}>{item}</li>)}
          </ul>
        )}
        <div className="da-guidance-actions">
          <button
            type="button"
            className="da-guidance-btn is-primary"
            onClick={() => navigate(createHref)}
          >
            <span>前往创建仪表盘</span>
            <Icon name="chevron" size="sm" />
          </button>
          <button
            type="button"
            className="da-guidance-btn is-secondary"
            onClick={() => navigate('/dashboards')}
          >
            查看已有看板
          </button>
        </div>
      </section>
    );
  }

  const links = modelingHandoffLinks(payload, userQuestion);
  const openWorkspaceLink = (href: string) => {
    if (!openKnowledgeWorkspace(href)) {
      navigate(href);
    }
  };

  const copyFeedback = async () => {
    const text = formatModelingFeedbackText(payload, userQuestion);
    try {
      await copyText(text);
      setCopied(true);
      toast('已复制问题说明，可发送给分析主题管理员维护发布。');
      window.setTimeout(() => setCopied(false), 2000);
    } catch {
      toast('复制失败，请手动选中文字复制。');
    }
  };

  return (
    <section className="da-guidance-card is-modeling" aria-label="口径与业务规则维护引导">
      <div className="da-guidance-head">
        <span className="da-guidance-icon" aria-hidden="true">
          <Icon name={payload.target === 'calibers' ? 'list' : 'model'} size="sm" />
        </span>
        <div className="da-guidance-title-wrap">
          <div className="da-guidance-meta-row">
            <span className="da-guidance-eyebrow">
              {payload.target === 'calibers' ? '口径配置引导' : '业务规则引导'}
            </span>
            {payload.groupName && (
              <span className="da-guidance-badge" title={payload.groupName}>
                <Icon name="book" size="sm" />
                <span>{payload.groupName}</span>
              </span>
            )}
          </div>
          <strong>
            {payload.canManage
              ? payload.target === 'calibers' ? '需核对或补充分析主题「口径」配置' : '需核对或补充分析主题「业务规则」'
              : '当前口径或取值需由分析主题管理员补充'}
          </strong>
          <p className="da-guidance-desc">{payload.issueSummary}</p>
        </div>
      </div>
      {!payload.canManage && (
        <p className="da-guidance-note">
          当前账号拥有该分析主题的问数权限；口径清单与业务规则由分析主题管理员维护并发布后生效。
        </p>
      )}
      <div className="da-guidance-actions">
        {links ? (
          <>
            <button
              type="button"
              className="da-guidance-btn is-primary"
              onClick={() => openWorkspaceLink(links.primaryHref)}
            >
              <span>{links.primaryLabel}</span>
              <span className="da-guidance-ext" aria-hidden="true">↗</span>
            </button>
            <button
              type="button"
              className="da-guidance-btn is-secondary"
              onClick={() => openWorkspaceLink(links.chatHref)}
            >
              <Icon name="chat" size="sm" />
              <span>{links.chatLabel}</span>
              <span className="da-guidance-ext" aria-hidden="true">↗</span>
            </button>
          </>
        ) : (
          <button
            type="button"
            className="da-guidance-btn is-secondary"
            onClick={() => void copyFeedback()}
          >
            <Icon name={copied ? 'check' : 'copy'} size="sm" />
            <span>{copied ? '已复制问题说明' : '复制问题说明发给管理员'}</span>
          </button>
        )}
      </div>
    </section>
  );
}
