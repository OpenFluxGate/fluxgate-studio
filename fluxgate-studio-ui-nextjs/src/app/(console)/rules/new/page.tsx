import { Suspense } from 'react';

import { RulesScreen } from '@/modules/console/screens/RulesScreen';

export default function PreparedNewRulePage() {
  return (
    <Suspense>
      <RulesScreen prepared="new" />
    </Suspense>
  );
}
