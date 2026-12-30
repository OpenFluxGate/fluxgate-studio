import { Suspense } from 'react';

import { RulesScreen } from '@/modules/console/screens/RulesScreen';

export default function PreparedChangePage() {
  return (
    <Suspense>
      <RulesScreen prepared="change" />
    </Suspense>
  );
}
