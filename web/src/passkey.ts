// nexxo-fp: 96c93265
import type { Schemas } from './api/client'

type Ceremony = Schemas['Ceremony']

function supported() {
  if (!window.PublicKeyCredential?.parseCreationOptionsFromJSON) {
    throw new Error('This browser does not support passkeys. Update it or use another one.')
  }
  return window.PublicKeyCredential
}

function result(flowId: string, credential: Credential | null): Schemas['CeremonyResult'] {
  if (!credential) throw new Error('No passkey was returned. Try again.')
  return { flowId, credential: (credential as PublicKeyCredential).toJSON() as unknown as Record<string, unknown> }
}

export async function createPasskey({ flowId, publicKey }: Ceremony) {
  const options = supported().parseCreationOptionsFromJSON(
    publicKey as unknown as PublicKeyCredentialCreationOptionsJSON,
  )
  return result(flowId, await navigator.credentials.create({ publicKey: options }))
}

export async function getPasskey({ flowId, publicKey }: Ceremony) {
  const options = supported().parseRequestOptionsFromJSON(
    publicKey as unknown as PublicKeyCredentialRequestOptionsJSON,
  )
  return result(flowId, await navigator.credentials.get({ publicKey: options }))
}
