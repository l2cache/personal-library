import {
  Alert,
  Anchor,
  Button,
  FileInput,
  Group,
  Loader,
  Modal,
  NativeSelect,
  Progress,
  Stack,
  TagsInput,
  Text,
  TextInput,
} from '@mantine/core'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { refreshSmartCollections } from '../../shared/collectionRefresh'
import { queryKeys } from '../../shared/queryKeys'
import { useRef, useState } from 'react'
import { Link } from 'react-router'
import { api, type UploadMetadata } from '../../api/client'
import { batchSavingsText } from './batchSavings'
import { uploadErrorMessage } from './uploadMessages'

interface UploadDialogProps {
  opened: boolean
  onClose: () => void
}

export function UploadDialog({ opened, onClose }: UploadDialogProps) {
  const queryClient = useQueryClient()
  const [file, setFile] = useState<File | null>(null)
  const [title, setTitle] = useState('')
  const [authors, setAuthors] = useState<string[]>([])
  const [tocPages, setTocPages] = useState('')
  const [tags, setTags] = useState<string[]>([])
  const [indexingMode, setIndexingMode] = useState<'SYNC' | 'BATCH'>('SYNC')
  const [progress, setProgress] = useState(0)
  /** All bytes have been sent: the book is stored and the service is identifying it. */
  const [identifying, setIdentifying] = useState(false)
  const controller = useRef<AbortController | null>(null)

  const upload = useMutation({
    mutationFn: (selected: File) => {
      controller.current = new AbortController()
      setIdentifying(false)
      const metadata: UploadMetadata = { title, authors, tocPages, tags, indexingMode }
      return api.uploadBook(selected, metadata, {
        onProgress: setProgress,
        onSent: () => setIdentifying(true),
        signal: controller.current.signal,
      })
    },
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: queryKeys.books })
      refreshSmartCollections(queryClient)
    },
    onSettled: () => setIdentifying(false),
  })

  function close() {
    // Closing while the bytes are still being sent cancels the upload and nothing is kept. Once they are sent the
    // book is stored and the service goes on identifying it, so the request is left to finish.
    if (!identifying) {
      controller.current?.abort()
    }
    controller.current = null
    setIdentifying(false)
    setFile(null)
    setTitle('')
    setAuthors([])
    setTocPages('')
    setTags([])
    setIndexingMode('SYNC')
    setProgress(0)
    upload.reset()
    onClose()
  }

  return (
    <Modal opened={opened} onClose={close} title="Add a book" transitionProps={{ duration: 0 }}>
      <Stack>
        {upload.isSuccess ? (
          <>
            <Alert color="green" title="Book added" data-testid="upload-success">
              {upload.data.originalFilename} ({upload.data.pageCount} pages) is now in your library.
              <Text size="sm" mt={4} data-testid="upload-identified">
                Catalogued as “{upload.data.title}”
                {upload.data.authors.length > 0 ? ` by ${upload.data.authors.map((a) => a.name).join(', ')}` : ''}.
              </Text>
            </Alert>
            {upload.data.identificationState === 'FALLBACK' && (
              <Alert color="orange" title="The book could not be identified" data-testid="upload-fallback">
                <Text size="sm">
                  The book is stored and listed with the title and authors found locally. Open it to correct them or to
                  retry the identification.
                </Text>
                <Anchor component={Link} to={`/books/${upload.data.id}`} size="sm" onClick={close}>
                  Open the book
                </Anchor>
              </Alert>
            )}
            <Group justify="flex-end">
              <Button onClick={close}>Close</Button>
            </Group>
          </>
        ) : (
          <>
            <FileInput
              label="PDF file"
              placeholder="Choose a PDF"
              accept="application/pdf"
              value={file}
              onChange={(selected) => {
                setFile(selected)
                upload.reset()
              }}
              disabled={upload.isPending}
            />
            <Text size="xs" c="dimmed">
              PDF only, up to 2,000 pages and 200 MiB.
            </Text>
            <Text size="xs" c="dimmed">
              Title and authors are optional. Leave them empty and the library identifies the book from its first and
              last pages; give both and it uses them as typed.
            </Text>
            <TextInput
              label="Title"
              value={title}
              onChange={(e) => setTitle(e.currentTarget.value)}
              disabled={upload.isPending}
            />
            <TagsInput
              label="Authors"
              placeholder="Type a name and press Enter"
              value={authors}
              onChange={setAuthors}
              splitChars={[]}
              disabled={upload.isPending}
            />
            <TextInput
              label="Table of contents pages"
              description="PDF pages that hold the table of contents, for example 5-8, 12"
              value={tocPages}
              onChange={(e) => setTocPages(e.currentTarget.value)}
              disabled={upload.isPending}
            />
            <TagsInput
              label="Tags"
              placeholder="Type a tag and press Enter"
              value={tags}
              onChange={setTags}
              splitChars={[]}
              disabled={upload.isPending}
            />
            <NativeSelect
              label="Indexing mode"
              description="How the rest of the indexing (contents, embeddings) is done. The book is in your catalog and can be read either way; you can change this later on the book page. In batch mode the tag and category decisions still run online (about 4 small calls per book), because a decision needs its answer before the next step."
              value={indexingMode}
              onChange={(e) => setIndexingMode(e.currentTarget.value === 'BATCH' ? 'BATCH' : 'SYNC')}
              data={[
                { value: 'SYNC', label: 'Synchronous: online calls, ready for questions in minutes, full price' },
                { value: 'BATCH', label: `Batch: vendor batch APIs, cheaper (${batchSavingsText()}), ready within a day` },
              ]}
              disabled={upload.isPending}
            />
            {upload.isPending && !identifying && (
              <Progress value={Math.round(progress * 100)} aria-label="Upload progress" animated />
            )}
            {upload.isPending && identifying && (
              <Group gap="xs" wrap="nowrap" data-testid="upload-identifying">
                <Loader size="xs" />
                <Text size="sm">
                  Identifying the book from its first and last pages… The PDF is already stored. Closing now does not
                  undo the upload; the book appears in your library when identification ends.
                </Text>
              </Group>
            )}
            {upload.isError && (
              <Alert color="red" title="The book was not added" data-testid="upload-error">
                {uploadErrorMessage(upload.error)}
              </Alert>
            )}
            <Group justify="flex-end">
              <Button variant="default" onClick={close}>
                {identifying ? 'Close' : 'Cancel'}
              </Button>
              <Button disabled={file === null} loading={upload.isPending} onClick={() => file && upload.mutate(file)}>
                Upload
              </Button>
            </Group>
          </>
        )}
      </Stack>
    </Modal>
  )
}
