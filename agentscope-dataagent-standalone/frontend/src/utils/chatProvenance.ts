import type { OnboardingStatus } from '../api/onboarding';

export function uniqueStarterQuestions(starters: OnboardingStatus['starters']): OnboardingStatus['starters'] {
  const seenQuestions = new Set<string>();
  return starters.filter(starter => {
    const key = starter.question.trim().toLowerCase();
    if (!key || seenQuestions.has(key)) return false;
    seenQuestions.add(key);
    return true;
  });
}
