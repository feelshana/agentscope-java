/**
 * The stylesheets of every page inside the application frame, in the order they have always applied.
 *
 * Pages are loaded one by one, but their styles are not independent: the chat page wears the knowledge
 * pages' picker, dataset dialogs wear the workspace's form, and later rules adjust earlier ones. Loaded
 * page by page, what a page looks like would depend on which pages were opened before it. So the frame
 * brings them all as one file (see `vite.config.ts`). A new stylesheet goes here unless one page alone
 * uses it; `tests/app-styles.test.mjs` asks for that decision.
 */
import './components/SessionHistory.css';
import './components/Onboarding.css';
import './admin-help.css';
import './components/GuidedTour.css';
import './components/AppShell.css';
import './components/AnalysisPanel.css';
import './components/TaskTrace.css';
import './components/LongQuestion.css';
import './components/AnswerFiles.css';
import './components/CitedAnswer.css';
import './components/AnswerActions.css';
import './components/AnswerFeedback.css';
import './components/ToolInspector.css';
import './components/KnowledgeDataPanel.css';
import './knowledge-workspace.css';
import './pages/MorePage.css';
import './pages/MobileWorkPage.css';
import './pages/PublicKnowledgeBasesPage.css';
import './pages/configure/DatasetsPage.css';
import './components/DataSources.css';
import './components/AssociateTablesModal.css';
import './components/ReadableCode.css';
import './components/modeling/EngineeringDialog.css';
import './components/modeling/CaliberPanel.css';
import './components/modeling/ModelingWorkbenchTheme.css';
import './pages/configure/KnowledgeWorkspaceShell.css';
import './detail-surfaces.css';
import './pages/configure/KnowledgeDetails.css';
import './pages/configure/DatasetGroupPage.css';
import './pages/configure/SemanticModelingPage.css';
import './pages/configure/ScheduledTasksPage.css';
import './secondary-pages.css';
import './pages/admin/model-services.css';
import './pages/admin/bi-sync.css';
import './pages/admin/table-sync.css';
import './pages/admin/AdminHistory.css';
