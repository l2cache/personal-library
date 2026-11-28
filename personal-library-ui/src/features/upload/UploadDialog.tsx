import { Alert, Button, FileInput, Group, Modal, NativeSelect, Progress, Stack, TagsInput, Text, TextInput } from '@mantine/core'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useRef, useState } from 'react'
import { api, type UploadMetadata } from '../../api/client'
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
  const controller = useRef<AbortController | null>(null)

  const upload = useMutation({
    mutationFn: (selected: File) => {
      controller.current = new AbortController()
      const metadata: UploadMetadata = { title, authors, tocPages, tags, indexingMode }
      return api.uploadBook(selected, metadata, setProgress, controller.current.signal)
    },
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ['books'] })
    },
  })

  function close() {
    // Closing while an upload runs cancels it.
    controller.current?.abort()
    controller.current = null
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
              disabled={upload.isPending}
            />
            <NativeSelect
              label="Indexing mode"
              description="How the book is indexed after it is catalogued"
              value={indexingMode}
              onChange={(e) => setIndexingMode(e.currentTarget.value === 'BATCH' ? 'BATCH' : 'SYNC')}
              data={[
                { value: 'SYNC', label: 'Synchronous (online calls, results sooner)' },
                { value: 'BATCH', label: 'Batch (vendor batch APIs, cheaper, up to a day)' },
              ]}
              disabled={upload.isPending}
            />
            {upload.isPending && (
              <Progress value={Math.round(progress * 100)} aria-label="Upload progress" animated />
            )}
            {upload.isError && (
              <Alert color="red" title="The book was not added" data-testid="upload-error">
                {uploadErrorMessage(upload.error)}
              </Alert>
            )}
            <Group justify="flex-end">
              <Button variant="default" onClick={close}>
                Cancel
              </Button>
              <Button
                disabled={file === null}
                loading={upload.isPending}
                onClick={() => file && upload.mutate(file)}
              >
                Upload
              </Button>
            </Group>
          </>
        )}
      </Stack>
    </Modal>
  )
}
