"use client";

import {useFormStatus} from "react-dom";

export default function SubmitButton({idle,pending}:{idle:string;pending:string}) {
  const {pending:busy}=useFormStatus();
  return <button type="submit" disabled={busy} aria-busy={busy}>{busy?pending:idle}</button>;
}
