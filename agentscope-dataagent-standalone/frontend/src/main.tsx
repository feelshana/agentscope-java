import React from 'react';
import ReactDOM from 'react-dom/client';
import { BrowserRouter, Routes, Route, Navigate, useLocation, useParams } from 'react-router-dom';

import './global.css';
import './workspace-overview.css';
// Answers and error notices also appear in the dashboard studio, which does not load `appStyles`.
import './components/ConversationPolish.css';

import LoginPage from './pages/LoginPage';
import BiEntryPage from './pages/BiEntryPage';
import AuthBootstrap from './components/AuthBootstrap';
import { getToken, isAdmin } from './api/auth';
import { APP_BASE } from './api/paths';
import SessionGate from './components/SessionGate';
import EditTierGate from './components/EditTierGate';
import LoadFailure from './components/LoadFailure';
import { modelingPath } from './pages/configure/knowledgeWorkspaceRoutes';
import { onStaleVersion } from './utils/staleVersion';

// Every page is a file of its own, read when somebody goes there: a page opened from elsewhere, like
// the dashboard studio, does not wait for all the others.
const shell = () => import('./components/AppShell');
const chat = () => import('./pages/ChatPage');
const AppShell = React.lazy(shell);
const ChatPage = React.lazy(chat);
const OntologyChatPage = React.lazy(() => import('./pages/OntologyChatPage'));
const WorkspacePage = React.lazy(() => import('./pages/WorkspacePage'));
const DeploymentPage = React.lazy(() => import('./pages/admin/DeploymentPage'));
const MorePage = React.lazy(() => import('./pages/MorePage'));
const MobileWorkPage = React.lazy(() => import('./pages/MobileWorkPage'));
const PublicKnowledgeBasesPage = React.lazy(() => import('./pages/PublicKnowledgeBasesPage'));
const KnowledgeBaseBrowsePage = React.lazy(() => import('./pages/KnowledgeBaseBrowsePage'));
const SkillsPage = React.lazy(() => import('./pages/configure/SkillsPage'));
const SubagentsPage = React.lazy(() => import('./pages/configure/SubagentsPage'));
const ChannelsPage = React.lazy(() => import('./pages/configure/ChannelsPage'));
const ToolsPage = React.lazy(() => import('./pages/configure/ToolsPage'));
const DatasetsPage = React.lazy(() => import('./pages/configure/DatasetsPage'));
const DataSourcesPage = React.lazy(() => import('./pages/configure/DataSourcesPage'));
const DatasetGroupPage = React.lazy(() => import('./pages/configure/DatasetGroupPage'));
const SemanticConfigPage = React.lazy(() => import('./pages/configure/SemanticConfigPage'));
const ScheduledTasksPage = React.lazy(() => import('./pages/configure/ScheduledTasksPage'));
const SettingsPage = React.lazy(() => import('./pages/configure/SettingsPage'));

const ProfilePage = React.lazy(() => import('./pages/ProfilePage'));
const AppearancePage = React.lazy(() => import('./pages/AppearancePage'));
const ContributionsPage = React.lazy(() => import('./pages/ContributionsPage'));
const UserBindingsPage = React.lazy(() => import('./pages/UserBindingsPage'));
const UsagePage = React.lazy(() => import('./pages/UsagePage'));

const OverviewPage = React.lazy(() => import('./pages/admin/OverviewPage'));
const ApprovalsPage = React.lazy(() => import('./pages/admin/ApprovalsPage'));
const InstancesPage = React.lazy(() => import('./pages/admin/InstancesPage'));
const AdminChannelsPage = React.lazy(() => import('./pages/admin/ChannelsPage'));
const ConfigPage = React.lazy(() => import('./pages/admin/ConfigPage'));
const ModelServicesPage = React.lazy(() => import('./pages/admin/ModelServicesPage'));
const BiSyncPage = React.lazy(() => import('./pages/admin/BiSyncPage'));
const TableSyncPage = React.lazy(() => import('./pages/admin/TableSyncPage'));
const DebugPage = React.lazy(() => import('./pages/admin/DebugPage'));
const AdminUsagePage = React.lazy(() => import('./pages/admin/UsagePage'));
const UsersPage = React.lazy(() => import('./pages/admin/UsersPage'));
const AdminSessionsPage = React.lazy(() => import('./pages/admin/SessionsPage'));
const AdminConversationHistoryPage = React.lazy(() => import('./pages/admin/AdminConversationHistoryPage'));
const GlobalAdministratorsPage = React.lazy(() => import('./pages/admin/GlobalAdministratorsPage'));
const AdminAgentsPage = React.lazy(() => import('./pages/admin/AgentsPage'));
const AdminAgentDetailPage = React.lazy(() => import('./pages/admin/AgentDetailPage'));
const AdminChannelDetailPage = React.lazy(() => import('./pages/admin/ChannelDetailPage'));

const DashboardsPage = React.lazy(() => import('./pages/DashboardsPage'));
const DataEaseDashboardsPage = React.lazy(() => import('./pages/DataEaseDashboardsPage'));
const DataEaseStudioPage = React.lazy(() => import('./pages/DataEaseStudioPage'));

onStaleVersion();
// Most people come for a chat: its two files are read side by side, not one after the other.
if ([`${APP_BASE}/chat`, `${APP_BASE}/`].includes(window.location.pathname) && getToken()) {
  shell().catch(() => undefined);
  chat().catch(() => undefined);
}

const dashboardPage = <React.Suspense fallback={<div role="status" style={{ padding: 32 }}>正在打开仪表盘…</div>}><DashboardsPage /></React.Suspense>;

function PrivateRoute({ children }: { children: React.ReactElement }) {
  return <SessionGate>{children}</SessionGate>;
}

function LegacyModelingRoute() {
  const { groupId = '' } = useParams();
  const { search, hash, state } = useLocation();
  return <Navigate replace to={{ pathname: modelingPath(groupId), search, hash }} state={state} />;
}

function AdminRoute({ children }: { children: React.ReactElement }) {
  const location = useLocation();
  if (!getToken()) return <Navigate to="/login" replace state={{ from: location }} />;
  if (!isAdmin()) return <Navigate to="/chat" replace />;
  return children;
}

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <LoadFailure><AuthBootstrap><BrowserRouter basename={APP_BASE || '/'}>
      <Routes>
        <Route path="/login" element={<LoginPage />} />
        <Route path="/bi-entry" element={<BiEntryPage />} />

        <Route path="/dataease-studio" element={<PrivateRoute><React.Suspense fallback={null}><DataEaseStudioPage /></React.Suspense></PrivateRoute>} />
        <Route element={<PrivateRoute><React.Suspense fallback={null}><AppShell /></React.Suspense></PrivateRoute>}>
          <Route index element={<Navigate to="/chat" replace />} />

          {/* Primary chat surface */}
          <Route path="/chat" element={<ChatPage />} />
          <Route path="/dashboards" element={dashboardPage} />
          <Route path="/dashboards/:dashboardId" element={dashboardPage} />
          <Route path="/dataease-dashboards" element={<DataEaseDashboardsPage />} />

          {/* Isolated ontology MCP agent page */}
          <Route path="/ontology" element={<OntologyChatPage />} />

          {/* Workspace browser (RUN-tier read-only allowed) */}
          <Route path="/workspace" element={<WorkspacePage />} />
          <Route path="/more/deployment" element={<DeploymentPage />} />
          <Route path="/more" element={<MorePage />} />
          <Route path="/more/mobilework" element={<MobileWorkPage />} />

          {/* Configuration pages — EDIT tier only */}
          <Route path="/configure/skills"    element={<EditTierGate><SkillsPage /></EditTierGate>} />
          <Route path="/configure/subagents" element={<EditTierGate><SubagentsPage /></EditTierGate>} />
          <Route path="/configure/channels"  element={<EditTierGate><ChannelsPage /></EditTierGate>} />
          <Route path="/configure/tools"     element={<EditTierGate><ToolsPage /></EditTierGate>} />
          {/* Datasets are per-user data, not agent config — no EDIT-tier gate. */}
          <Route path="/configure/datasets"  element={<DatasetsPage />} />
          <Route path="/configure/datasources" element={<DataSourcesPage />} />
          <Route path="/configure/datasets/:groupId" element={<DatasetGroupPage />}>
            <Route path="table/:datasetId" element={null} />
            <Route path="modeling" element={null} />
          </Route>
          {/* Legacy modeling routes converge into knowledge bases. */}
          <Route path="/configure/modeling" element={<Navigate to="/configure/datasets" replace />} />
          <Route path="/configure/modeling/:groupId" element={<LegacyModelingRoute />} />
          <Route path="/configure/semantic"  element={<SemanticConfigPage />} />
          <Route path="/configure/scheduled-tasks"  element={<ScheduledTasksPage />} />
          <Route path="/configure/settings"  element={<EditTierGate><SettingsPage /></EditTierGate>} />

          {/* User utility pages */}
          <Route path="/profile" element={<ProfilePage />} />
          <Route path="/appearance" element={<AppearancePage />} />
          <Route path="/contributions" element={<ContributionsPage />} />
          <Route path="/bindings" element={<UserBindingsPage />} />
          <Route path="/usage" element={<UsagePage />} />

          {/* Admin pages */}
          <Route path="/admin/overview"        element={<AdminRoute><OverviewPage /></AdminRoute>} />
          <Route path="/admin/instances"       element={<AdminRoute><InstancesPage /></AdminRoute>} />
          <Route path="/admin/sessions"        element={<AdminRoute><AdminSessionsPage /></AdminRoute>} />
          <Route path="/admin/conversation-history" element={<AdminRoute><AdminConversationHistoryPage /></AdminRoute>} />
          <Route path="/admin/administrators"  element={<AdminRoute><GlobalAdministratorsPage /></AdminRoute>} />
          <Route path="/admin/channels"        element={<AdminRoute><AdminChannelsPage /></AdminRoute>} />
          <Route path="/admin/channels/:id"    element={<AdminRoute><AdminChannelDetailPage /></AdminRoute>} />
          <Route path="/admin/agents"          element={<AdminRoute><AdminAgentsPage /></AdminRoute>} />
          <Route path="/admin/agents/:id"      element={<AdminRoute><AdminAgentDetailPage /></AdminRoute>} />
          <Route path="/admin/approvals"       element={<AdminRoute><ApprovalsPage /></AdminRoute>} />
          <Route path="/admin/users"           element={<AdminRoute><UsersPage /></AdminRoute>} />
          <Route path="/admin/usage"           element={<AdminRoute><AdminUsagePage /></AdminRoute>} />
          <Route path="/admin/config"          element={<AdminRoute><ConfigPage /></AdminRoute>} />
          <Route path="/knowledge-bases/:groupId" element={<KnowledgeBaseBrowsePage />} />
          <Route path="/admin/public-knowledge-bases" element={<AdminRoute><PublicKnowledgeBasesPage /></AdminRoute>} />
          <Route path="/admin/models"          element={<AdminRoute><ModelServicesPage /></AdminRoute>} />
          <Route path="/admin/bi-sync"         element={<AdminRoute><TableSyncPage /></AdminRoute>} />
          <Route path="/admin/bi-sync/legacy"  element={<AdminRoute><BiSyncPage /></AdminRoute>} />
          <Route path="/admin/debug"           element={<AdminRoute><DebugPage /></AdminRoute>} />
        </Route>

        <Route path="*" element={<Navigate to="/chat" replace />} />
      </Routes>
    </BrowserRouter></AuthBootstrap></LoadFailure>
  </React.StrictMode>,
);
